package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.ChatTypeDecoration;
import net.minecraft.network.chat.ChatTypeDecoration.Parameter;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.PlayerChatMessage;

import java.util.IdentityHashMap;
import java.util.UUID;

/**
 * One instance per ordinary player broadcast. Observing a second decoration must never modify its
 * result: that component can still be cached by the formatter or inspected by moderation. Prepare
 * display edits once and apply them only to an outgoing copy of an unambiguous body.
 */
public final class BodyProjector {
	private final LocalRenderProfile profile;
	private UUID author;
	private BodyLayout sender;
	private BodyLayout observed;
	private BodyLayout approved;
	private BodyLayout displayed;
	private boolean sawDecoration;
	private IdentityHashMap<ComponentContents, LocalBodyText> edits;

	public BodyProjector(LocalRenderProfile profile) {
		this.profile = profile;
	}

	/** Capture only the existing player display component, not a guessed name or its string form. */
	public void sender(Component displayName) {
		sender = inspect(displayName);
	}

	public void observe(Component decorated) {
		if (author != null) return;
		// A nested, even identical, decoration cannot claim the outer invocation's body.
		observed = sawDecoration ? null : inspect(decorated);
		sawDecoration = true;
	}

	private static BodyLayout inspect(Component root) {
		try {
			return BodyLayout.read(root);
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	/** Use only at the ordinary PlayerList factory call, never at a global message factory. */
	public PlayerChatMessage display(PlayerChatMessage message) {
		if (author != null || message.isSystem() || message.filterMask() == null || !message.filterMask().isEmpty()) return message;
		author = message.sender();
		try {
			Component original = message.decoratedContent();
			approved = displayed = inspect(original);
			// Visibility is independent of the local rendering flags.
			if (observed != null && !observed.agreesWith(approved)) observed = null;
			if (approved == null || !profile.enabled()) return message;
			if (sawDecoration) {
				// The renderer may already hold a complete line. Do not also modify the underlying body.
				if (observed != null) edits = observed.edits(profile);
				return message;
			}
			var changes = approved.edits(profile);
			if (changes.isEmpty()) return message;
			Component enhanced = BodyLayout.apply(original, changes);
			BodyLayout layout = inspect(enhanced);
			if (layout == null) return message;
			PlayerChatMessage copy = message.withUnsignedContent(enhanced);
			displayed = layout;
			return copy;
		} catch (RuntimeException ignored) {
			// Render failure must not cancel the original broadcast or log its text.
			return message;
		}
	}

	/**
	 * A one-argument format string can display an entire preformatted line in the sender slot.
	 * Recognize the vanilla parameter semantics, not a particular registry key or installed mod.
	 */
	private static Parameter singleSlot(ChatTypeDecoration decoration) {
		var parameters = decoration.parameters();
		int slot = switch (decoration.translationKey()) {
			case "%s", "%1$s" -> 0;
			case "%2$s" -> 1;
			default -> -1;
		};
		return slot >= 0 && slot < parameters.size() ? parameters.get(slot) : null;
	}

	/**
	 * Only a veto signal. Caller must already have associated the packet with the correct message,
	 * sender, session and standard broadcast. Check the original bound before calling project().
	 */
	public boolean isVisible(PlayerChatMessage outgoing, ChatType.Bound bound) {
		if (approved == null || !author.equals(outgoing.sender()) || outgoing.filterMask() == null || !outgoing.filterMask().isEmpty()) return false;
		try {
			ChatTypeDecoration chat = bound.chatType().value().chat();
			Parameter slot = singleSlot(chat);
			if (slot == Parameter.SENDER) {
				boolean singleLine = bound.targetName().isEmpty() && singleSlot(bound.chatType().value().narration()) == Parameter.SENDER;
				return BodyLayout.visibleSenderLine(bound.name(), approved, singleLine ? observed : null, sender, author);
			}
			BodyLayout target = inspect(outgoing.decoratedContent());
			if (target == null) return false;
			if (chat.equals(ChatType.DEFAULT_CHAT_DECORATION)) {
				return target.agreesWith(displayed) || target.agreesWith(approved);
			}
			return slot == Parameter.CONTENT && (target.containsBody(displayed, author, sender) || target.containsBody(approved, author, sender));
		} catch (RuntimeException ignored) {
			return false;
		}
	}

	/** Only project an observed, complete terminal body after a positively identified sender. */
	public ChatType.Bound project(ChatType.Bound bound) {
		return project(bound, true);
	}

	public ChatType.Bound project(ChatType.Bound bound, boolean colors) {
		// A renderer may have stripped styles for this player. Never reintroduce color in its output.
		if (!colors) return bound;
		if (edits == null || edits.isEmpty() || bound.targetName().isPresent()) return bound;
		try {
			ChatType type = bound.chatType().value();
			if (singleSlot(type.chat()) != Parameter.SENDER || singleSlot(type.narration()) != Parameter.SENDER) return bound;
			BodyLayout line = inspect(bound.name());
			if (line == null || !line.endsWithBody(observed, sender, author)) return bound;
			Component projected = BodyLayout.apply(bound.name(), edits);
			return new ChatType.Bound(bound.chatType(), projected, bound.targetName());
		} catch (RuntimeException ignored) {
			return bound;
		}
	}
}
