package com.xujiayao.discord_mc_chat.server;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.Mode;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.server.discord.DiscordManager;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Captures the publication targets and recipient policy for one authenticated connection.
 *
 * @author Xujiayao
 */
record PlayerChatRoute(String key, String discordId, boolean relay, boolean sourceAlerts, boolean personalFilters) {
	static PlayerChatRoute configured(String source) {
		boolean relay = ModeManager.getMode() == Mode.STANDALONE
				&& ConfigManager.getBoolean("broadcasts.minecraft_to_minecraft.player.chat", false);
		List<String> destinations = new ArrayList<>();
		if (relay) {
			for (String name : ConfigManager.servers().names()) {
				if (!source.equals(name)) destinations.add(name);
			}
		}
		return create(source, DiscordManager.playerChatChannelId(), destinations,
				ConfigManager.getBoolean("account_linking.mention_notifications.enable", false)
						&& ConfigManager.getBoolean("account_linking.mention_notifications.notify_on_same_server_mentions", true),
				ConfigManager.getBoolean("broadcasts.forward_chat_when_sender_is_ignored", false));
	}

	static PlayerChatRoute create(String source, String discordId, List<String> destinations, boolean alerts, boolean personalFilters) {
		StringBuilder key = new StringBuilder(source.length() + ":" + source + "/" + discordId + "/");
		key.append(personalFilters).append('/');
		destinations.stream().sorted().forEach(name -> key.append(name.length()).append(':').append(name));
		return new PlayerChatRoute(UUID.nameUUIDFromBytes(key.toString().getBytes(StandardCharsets.UTF_8)).toString(),
				discordId, !destinations.isEmpty(), alerts, personalFilters);
	}

	boolean publish() {
		return !discordId.isEmpty() || relay;
	}
}
