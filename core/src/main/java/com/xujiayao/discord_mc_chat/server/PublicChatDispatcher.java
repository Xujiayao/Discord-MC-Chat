package com.xujiayao.discord_mc_chat.server;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.PublicPlayerChat;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.MentionLookup;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.SourceMentionNotice;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.MinecraftRelayPacket;
import com.xujiayao.discord_mc_chat.server.discord.DiscordManager;
import com.xujiayao.discord_mc_chat.server.message.MinecraftMessageParser;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import io.netty.channel.Channel;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Delivers approved chat in order on a bounded worker outside the Netty event loop.
 *
 * @author Xujiayao
 */
final class PublicChatDispatcher implements AutoCloseable {
	private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
			new ArrayBlockingQueue<>(2000), ExecutorServiceUtils.newThreadFactory("DMCC-PlayerChat"));
	private final LinkedHashSet<Key> recent = new LinkedHashSet<>();
	/** Identifies one message from a particular source server. */
	private record Key(String source, UUID id) {}

	/** Destinations and live alerts permitted for one event. */
	record Targets(boolean discord, boolean relay, boolean sourceNotice, boolean relayNotice) {
		static Targets forEvent(PlayerChatRoute route, boolean replay, boolean relayMentions) {
			return new Targets(!route.discordId().isEmpty(), route.relay(), !replay && route.sourceAlerts(),
					!replay && route.relay() && relayMentions);
		}
	}

	void lookup(Channel channel, PlayerChatRoute route, MentionLookup request) {
		if (route.publish() || !route.sourceAlerts() || request.tokens == null || request.tokens.isEmpty()
				|| request.tokens.size() > 32 || request.id == null || request.displayName == null) return;
		long start = System.nanoTime();
		try {
			worker.execute(() -> guard("MentionLookup", () -> {
				if (!channel.isActive() || !fresh(start)) return;
				var parsed = MinecraftMessageParser.parseNotificationTokens(request.tokens);
				if (channel.isActive() && fresh(start) && (parsed.mentionEveryone() || !parsed.mentionedPlayerUuids().isEmpty())) {
					channel.writeAndFlush(new SourceMentionNotice(request.id, MinecraftMessageParser.getMentionNotificationText(request.displayName),
							ConfigManager.getString("account_linking.mention_notifications.style", "title"), parsed.mentionedPlayerUuids(), parsed.mentionEveryone()));
				}
			}));
		} catch (RejectedExecutionException busy) {
			LOGGER.warn(I18nManager.getDmccTranslation("server.network.chat_busy"));
		}
	}

	private boolean fresh(long start) {
		return !worker.isShutdown() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5);
	}

	void submit(String source, Channel channel, PlayerChatRoute route, PublicPlayerChat chat) {
		if (chat.id == null || chat.author == null || chat.body == null || chat.body.isBlank() || chat.body.length() > 4096
				|| chat.playerName == null || chat.displayName == null || chat.textures == null || !route.key().equals(chat.route)) return;
		if (!route.publish()) return;
		long start = System.nanoTime();
		List<Channel> destinations = route.relay() ? NetworkManager.chatDestinations(source) : List.of();
		try {
			worker.execute(() -> {
				if (!claim(source, chat.id)) return;
				guard(source, () -> deliver(source, channel, route, chat, start, destinations));
			});
		} catch (RejectedExecutionException busy) {
			LOGGER.warn(I18nManager.getDmccTranslation("server.network.chat_busy"));
		}
	}

	// Called only on the ordered worker. IDs survive reconnects, but do not claim exactly-once network delivery.
	boolean claim(String source, UUID id) {
		if (!recent.add(new Key(source, id))) return false;
		if (recent.size() > 8192) recent.removeFirst();
		return true;
	}

	private void guard(String source, Runnable action) {
		if (worker.isShutdown()) return;
		try {
			action.run();
		} catch (RuntimeException e) {
			LOGGER.error(I18nManager.getDmccTranslation("server.network.packet_handler_failed", source, "PublicPlayerChat"), e);
		}
	}

	private void deliver(String source, Channel channel, PlayerChatRoute route, PublicPlayerChat chat, long start, List<Channel> destinations) {
		Targets targets = Targets.forEvent(route, chat.replay || !fresh(start), ConfigManager.getBoolean("account_linking.mention_notifications.enable", false)
				&& ConfigManager.getBoolean("message_parsing.minecraft_relay.mentions", false));
		var parsed = MinecraftMessageParser.parsePublicChat(chat.body, targets.discord(), !destinations.isEmpty(), targets.sourceNotice());
		if (worker.isShutdown()) return;
		boolean mentioned = parsed.mentionEveryone() || !parsed.mentionedPlayerUuids().isEmpty();
		String style = ConfigManager.getString("account_linking.mention_notifications.style", "title");
		if (targets.sourceNotice() && mentioned && channel.isActive() && fresh(start)) {
			guard(source, () -> channel.writeAndFlush(new SourceMentionNotice(chat.id, MinecraftMessageParser.getMentionNotificationText(chat.displayName),
					style, parsed.mentionedPlayerUuids(), parsed.mentionEveryone())));
		}
		if (!destinations.isEmpty()) guard(source, () -> {
			var relay = new MinecraftRelayPacket(MinecraftMessageParser.buildUserMessageSegments(source, chat.displayName,
					ServerHandler.resolveDisplayRoleColor(chat.author.toString()), parsed.minecraftSegments()));
			if (targets.relayNotice() && mentioned && fresh(start) && channel.isActive()) {
				relay.mentionNotificationText = MinecraftMessageParser.getMentionNotificationText(chat.displayName);
				relay.mentionNotificationStyle = style;
				relay.mentionedPlayerUuids = List.copyOf(parsed.mentionedPlayerUuids());
				relay.mentionEveryone = parsed.mentionEveryone();
			}
			for (Channel destination : destinations) {
				if (destination.isActive()) guard(source, () -> destination.writeAndFlush(relay));
			}
		});
		if (targets.discord() && !worker.isShutdown()) {
			DiscordManager.sendPublicPlayerChat(source, route.discordId(), Map.of(
					"player_uuid", chat.author.toString(), "player_name", chat.playerName, "display_name", chat.displayName,
					"player_textures", chat.textures, "server", source, "message", parsed.discordContent()));
		}
	}

	@Override public void close() {
		int cancelled = worker.shutdownNow().size();
		if (cancelled > 0) LOGGER.warn(I18nManager.getDmccTranslation("server.network.chat_shutdown", cancelled));
	}
}
