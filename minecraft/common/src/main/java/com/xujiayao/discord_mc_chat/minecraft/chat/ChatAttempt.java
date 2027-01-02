package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.xujiayao.discord_mc_chat.client.ChatSession;
import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.events.MinecraftEvents;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.SourceMentionNotice;
import net.minecraft.network.chat.ChatDecorator;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.FilteredText;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.player.ChatVisiblity;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Associates a filtered player chat callback with its broadcast and visible recipients.
 *
 * @author Xujiayao
 */
public final class ChatAttempt {
	private static final ScopedValue<ChatAttempt> CURRENT = ScopedValue.newInstance();
	private static final NoticeWindow<ServerGamePacketListenerImpl> NOTICES = new NoticeWindow<>(System::nanoTime);

	private final ServerPlayer author;
	private final ChatSession.State session = ChatSession.current();
	private final BroadcastEvidence evidence;
	private final BodyProjector projector = new BodyProjector(session.rendering());
	private final Set<ServerGamePacketListenerImpl> visible = new HashSet<>();
	private PlayerChatMessage initial;
	private PlayerChatMessage approved;
	private String semanticText;
	private ServerPlayer recipient;
	private PlayerChatMessage sending;
	private ClientboundPlayerChatPacket outgoing;

	private ChatAttempt(ServerPlayer author, FilteredText result) {
		this.author = author;
		evidence = new BroadcastEvidence(result != null && result.mask().isEmpty());
	}

	public static Consumer<FilteredText> wrap(ServerPlayer player, Consumer<FilteredText> original) {
		return result -> {
			var attempt = new ChatAttempt(player, result);
			// Bind at execution, NOT while the future is being scheduled. An exceptional return cannot commit.
			ScopedValue.where(CURRENT, attempt).run(() -> original.accept(result));
			attempt.commit();
		};
	}

	public static void arm(PlayerChatMessage message) {
		if (!CURRENT.isBound()) return;
		var a = CURRENT.get();
		a.initial = message;
		if (message.isSystem() || !message.filterMask().isEmpty() || !message.sender().equals(a.author.getUUID())) a.evidence.reject();
		a.evidence.arm();
	}

	public static ChatDecorator observe(ChatDecorator existing) {
		if (existing == null || !CURRENT.isBound() || !CURRENT.get().evidence.decorating()) return existing;
		var owner = CURRENT.get();
		return (player, input) -> {
			Component output = existing.decorate(player, input);
			if (output != null && CURRENT.isBound() && CURRENT.get() == owner && owner.evidence.decorating() && owner.author == player) {
				owner.projector.observe(output);
			}
			return output;
		};
	}

	public static void enterPlayer() {
		if (CURRENT.isBound()) CURRENT.get().evidence.enterPlayer();
	}

	private boolean same(PlayerChatMessage m) {
		return initial != null && !m.isSystem() && m.filterMask().isEmpty() && initial.link().equals(m.link())
				&& Objects.equals(initial.signature(), m.signature()) && initial.signedBody().equals(m.signedBody());
	}

	public static void route(ServerPlayer sender, PlayerChatMessage message, ChatType.Bound type, List<ServerPlayer> players) {
		if (!CURRENT.isBound()) return;
		var a = CURRENT.get();
		if (sender != a.author || !a.same(message) || !type.chatType().is(ChatType.CHAT)) a.evidence.reject();
		a.evidence.route();
		for (var peer : players) a.evidence.expect(peer.getUUID());
	}

	public static PlayerChatMessage display(PlayerChatMessage m) {
		if (!CURRENT.isBound()) return m;
		var a = CURRENT.get();
		a.evidence.beginLoop();
		if (!a.evidence.inLoop() || !a.same(m)) {
			a.evidence.reject();
			return m;
		}
		// Only this argument is for display. The message held by the loop and the moderation text stay intact.
		a.approved = m;
		a.semanticText = m.decoratedContent().getString();
		if (a.semanticText.isBlank() || (a.initial.unsignedContent() != null && m.unsignedContent() == null)) {
			a.evidence.reject();
			return m;
		}
		a.projector.sender(a.author.getDisplayName());
		return a.projector.display(m);
	}

	public static void visiting(ServerPlayer player) {
		if (!CURRENT.isBound()) return;
		var a = CURRENT.get();
		a.evidence.visit(player.getUUID(), player.getChatVisibility() == ChatVisiblity.FULL);
		a.recipient = player;
	}

	public static void prepare(ServerPlayer player, PlayerChatMessage message) {
		if (!CURRENT.isBound()) return;
		var a = CURRENT.get();
		if (!a.evidence.inLoop()) return;
		if (a.recipient != player || !a.same(message) || a.sending != null) a.evidence.reject();
		else a.sending = message;
	}

	public static Packet<?> sending(ServerPlayer player, Packet<?> packet) {
		if (!CURRENT.isBound()) return packet;
		var a = CURRENT.get();
		if (!a.evidence.inLoop()) return packet;
		if (packet instanceof ClientboundPlayerChatPacket chat && player == a.recipient && a.outgoing == null
				&& a.sending != null && Objects.equals(a.sending.unsignedContent(), chat.unsignedContent().orElse(null))
				&& chat.sender().equals(a.author.getUUID()) && chat.filterMask().isEmpty()
				&& chat.index() == a.initial.link().index() && Objects.equals(chat.signature().orElse(null), a.initial.signature())
				&& chat.body().content().equals(a.initial.signedContent()) && a.projector.isVisible(a.sending, chat.chatType())) {
			var bound = a.projector.project(chat.chatType(), player.canChatInColor());
			a.outgoing = bound == chat.chatType() ? chat : new ClientboundPlayerChatPacket(chat.globalIndex(), chat.sender(), chat.index(),
					chat.signature(), chat.body(), chat.unsignedContent(), chat.filterMask(), bound);
			return a.outgoing;
		} else a.evidence.reject();
		return packet;
	}

	/** Confirmation of dispatch to Connection, not a network or screen acknowledgement. */
	public static void dispatched(Object connection, Packet<?> packet) {
		if (!CURRENT.isBound() || !(packet instanceof ClientboundPlayerChatPacket)) return;
		var a = CURRENT.get();
		if (!a.evidence.inLoop()) return;
		if (packet != a.outgoing || a.recipient == null || connection != a.recipient.connection) {
			a.evidence.reject();
			return;
		}
		a.evidence.delivered(a.recipient.getUUID());
		a.visible.add(a.recipient.connection);
		a.recipient = null;
		a.sending = null;
		a.outgoing = null;
	}

	public static void finish(ServerPlayer sender, PlayerChatMessage m, ChatType.Bound type) {
		if (!CURRENT.isBound()) return;
		var a = CURRENT.get();
		if (sender != a.author || !type.chatType().is(ChatType.CHAT) || !a.same(m) || a.approved != m
				|| !m.decoratedContent().getString().equals(a.semanticText)) a.evidence.reject();
		a.evidence.finish(a.session.personalFilters());
	}

	public static void complete() {
		if (CURRENT.isBound()) CURRENT.get().evidence.complete();
	}

	private void commit() {
		if (!evidence.consume() || !session.isCurrent() || !same(approved)
				|| !approved.decoratedContent().getString().equals(semanticText)) return;
		boolean alert = session.live() && session.notifySource() && semanticText.contains("@");
		if (!session.publish() && !alert) return;
		UUID id = UUID.randomUUID();
		if (alert) NOTICES.remember(id, session.owner(), visible);
		// No future listener can recover a raw signed body or trigger a translation download.
		EventManager.post(new MinecraftEvents.PlayerChat(id, session, semanticText, author));
	}

	public static void notifyVisible(SourceMentionNotice notice, Consumer<ServerPlayer> send) {
		var current = ChatSession.current();
		if (!current.live() || !current.notifySource()) return;
		for (var connection : NOTICES.take(notice.id, current.owner())) {
			var player = connection.player;
			if (player.connection == connection && !player.hasDisconnected() && player.getChatVisibility() == ChatVisiblity.FULL
					&& (notice.everyone || notice.recipients.contains(player.getStringUUID()))) send.accept(player);
		}
	}

	public static void clearNotices() { NOTICES.clear(); }
}
