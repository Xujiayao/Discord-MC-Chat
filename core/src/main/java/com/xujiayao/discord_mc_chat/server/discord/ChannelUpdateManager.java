package com.xujiayao.discord_mc_chat.server.discord;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.Mode;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.requests.RestAction;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Updates Discord topics and voice channel names from game server status.
 *
 * @author Xujiayao
 */
public final class ChannelUpdateManager {

	private static final int INFO_REQUEST_TIMEOUT_SECONDS = 3;
	private static final int ONLINE_ASYNC_UPDATE_TIMEOUT_SECONDS = 10;
	private static final int SHUTDOWN_UPDATE_TIMEOUT_SECONDS = 10;

	private static ScheduledExecutorService channelUpdateExecutor;
	private static ScheduledFuture<?> channelUpdateTask;

	private ChannelUpdateManager() {
	}

	public static void start() {
		if (isJdaUnavailable(DiscordManager.getJda())) {
			return;
		}

		if (isAllUpdateDisabled()) {
			return;
		}

		int intervalMinutes = Math.max(1, ConfigManager.getInt("channel_updating.interval_minutes", 10));
		synchronized (ChannelUpdateManager.class) {
			if (channelUpdateExecutor == null || channelUpdateExecutor.isShutdown()) {
				channelUpdateExecutor = Executors.newSingleThreadScheduledExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-ChannelUpdate"));
			}
			if (channelUpdateTask != null) {
				channelUpdateTask.cancel(false);
			}

			channelUpdateTask = channelUpdateExecutor.scheduleWithFixedDelay(() -> {
				try {
					doUpdateChannelsAsync();
				} catch (Exception e) {
					LOGGER.warn(I18nManager.getDmccTranslation("discord.manager.channel_update_failed", e.getMessage()));
				}
			}, 10, intervalMinutes * 60L, TimeUnit.SECONDS);
		}
	}

	/**
	 * For single_server shutdown flow: push an offline status update and block until requests complete.
	 */
	public static void updateOfflineForSingleServerShutdownAndWait() {
		if (ModeManager.getMode() != Mode.SINGLE_SERVER) {
			return;
		}

		updateOfflineAndWait();
	}

	/**
	 * For standalone shutdown flow: push an offline status update before the bot disconnects and block until
	 * requests complete, so the channels do not keep showing the last known online state.
	 */
	public static void updateOfflineForStandaloneShutdownAndWait() {
		if (ModeManager.getMode() != Mode.STANDALONE) {
			return;
		}

		updateOfflineAndWait();
	}

	private static void updateOfflineAndWait() {
		// Shutdown runs even when initialization never got as far as starting the bot (for example when
		// config.yml failed validation); there is no channel state to push in that case.
		if (isJdaUnavailable(DiscordManager.getJda())) {
			return;
		}

		if (isAllUpdateDisabled()) {
			return;
		}

		try {
			updateChannels(emptyContext(Instant.now().getEpochSecond()), UpdatePolicy.SHUTDOWN);
		} catch (Exception e) {
			LOGGER.warn(I18nManager.getDmccTranslation("discord.manager.channel_update_failed", e.getMessage()));
		}
	}

	private static void doUpdateChannelsAsync() {
		if (isJdaUnavailable(DiscordManager.getJda())) {
			return;
		}

		ChannelUpdateContext context = collectContext();
		var policy = ModeManager.getMode() == Mode.SINGLE_SERVER && context.onlineServerCount() > 0
				? UpdatePolicy.BEST_EFFORT : UpdatePolicy.QUEUED;
		updateChannels(context, policy);
	}

	private static void updateChannels(ChannelUpdateContext context, UpdatePolicy policy) {
		updateTextChannelTopics(context, policy);
		if (ConfigManager.getBoolean("channel_updating.voice_channel_updating.enable", false)) {
			updateVoiceChannelName("server_status_channel_id", buildServerStatusChannelName(context), policy);
			updateVoiceChannelName("player_count_channel_id", buildPlayerCountChannelName(context), policy);
		}
	}

	private static ChannelUpdateContext collectContext() {
		long nowEpochSeconds = Instant.now().getEpochSecond();

		List<CommandPackets.Info.ResponsePacket> onlinePackets = NetworkManager.requestInfoSnapshot(INFO_REQUEST_TIMEOUT_SECONDS)
				.values()
				.stream()
				.filter(packet -> packet != null && packet.maxPlayerCount > 0)
				.toList();

		if (onlinePackets.isEmpty()) {
			return emptyContext(nowEpochSeconds);
		}

		// Sum player counts across servers and use the earliest startup time.
		int onlinePlayerCount = 0;
		int maxPlayerCount = 0;
		int playersEverJoined = 0;
		long maxUptimeSeconds = 0L;
		for (CommandPackets.Info.ResponsePacket packet : onlinePackets) {
			onlinePlayerCount += packet.onlinePlayerCount;
			maxPlayerCount += packet.maxPlayerCount;
			playersEverJoined += packet.playersEverJoined;
			maxUptimeSeconds = Math.max(maxUptimeSeconds, Math.max(0L, packet.uptimeSeconds));
		}
		int onlineServerCount = onlinePackets.size();
		long serverStartedTime = Math.max(0L, nowEpochSeconds - maxUptimeSeconds);
		String onlineServerList = onlinePackets.stream()
				.map(packet -> packet.serverName == null ? "unknown" : packet.serverName)
				.sorted(String.CASE_INSENSITIVE_ORDER)
				.collect(Collectors.joining(", "));

		return new ChannelUpdateContext(
				nowEpochSeconds,
				onlinePlayerCount,
				maxPlayerCount,
				playersEverJoined,
				onlineServerCount,
				onlineServerList,
				serverStartedTime
		);
	}

	private static void updateTextChannelTopics(ChannelUpdateContext context, UpdatePolicy policy) {
		if (!ConfigManager.getBoolean("channel_updating.channel_topic_updating.enable", false)) {
			return;
		}

		JsonNode channelsNode = ConfigManager.getConfigNode("channel_updating.channel_topic_updating.channels");
		if (!channelsNode.isArray()) {
			return;
		}

		String topic = buildTopic(context);
		if (topic.isBlank()) {
			return;
		}

		for (int i = 0; i < channelsNode.size(); i++) {
			JsonNode node = channelsNode.get(i);
			String identifier = node.asString("").trim();
			String configPath = "channel_updating.channel_topic_updating.channels[" + i + "]";
			if (identifier.isBlank()) {
				LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_identifier_missing", configPath));
				continue;
			}
			TextChannel channel = resolveTextChannel(identifier, configPath);
			if (channel == null) {
				continue;
			}

			if (policy == UpdatePolicy.SHUTDOWN && topic.equals(channel.getTopic())) continue;
			applyUpdate(policy, () -> channel.getManager().setTopic(topic));
		}
	}

	private static void updateVoiceChannelName(String key, String name, UpdatePolicy policy) {
		String configPath = "channel_updating.voice_channel_updating." + key;
		String channelId = ConfigManager.getString(configPath, "");
		if (channelId.isBlank()) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_identifier_missing", configPath));
			return;
		}
		if (name.isBlank()) return;

		String normalizedChannelId = channelId.trim();
		for (int i = 0; i < normalizedChannelId.length(); i++) {
			if (!Character.isDigit(normalizedChannelId.charAt(i))) {
				LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_not_found", channelId));
				return;
			}
		}

		JDA jda = DiscordManager.getJda();
		if (jda == null) {
			return;
		}

		VoiceChannel channel = jda.getVoiceChannelById(normalizedChannelId);
		if (channel == null) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_not_found", channelId));
			return;
		}

		if (policy == UpdatePolicy.SHUTDOWN && name.equals(channel.getName())) return;
		applyUpdate(policy, () -> channel.getManager().setName(name));
	}

	/** Online single-server edits may expire; shutdown waits for the final offline update. */
	private enum UpdatePolicy { QUEUED, BEST_EFFORT, SHUTDOWN }

	private static void applyUpdate(UpdatePolicy policy, Supplier<RestAction<Void>> edit) {
		try {
			RestAction<Void> action = edit.get();
			switch (policy) {
				case SHUTDOWN -> action.timeout(SHUTDOWN_UPDATE_TIMEOUT_SECONDS, TimeUnit.SECONDS).complete();
				case BEST_EFFORT -> action.timeout(ONLINE_ASYNC_UPDATE_TIMEOUT_SECONDS, TimeUnit.SECONDS).queue(null, _ -> {});
				case QUEUED -> action.queue(null, ChannelUpdateManager::logUpdateFailure);
			}
		} catch (RuntimeException e) {
			logUpdateFailure(e);
		}
	}

	private static void logUpdateFailure(Throwable error) {
		LOGGER.warn(I18nManager.getDmccTranslation("discord.manager.channel_update_failed", error.getMessage()));
	}

	private static TextChannel resolveTextChannel(String identifier, String configPath) {
		JDA jda = DiscordManager.getJda();
		if (jda == null) {
			return null;
		}
		if (identifier == null || identifier.isBlank()) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_identifier_missing", configPath));
			return null;
		}

		if (DiscordManager.CHAT_CHANNEL.equals(identifier)) return DiscordManager.chatTopicChannel(jda);

		List<TextChannel> channels = jda.getTextChannelsByName(identifier, true);
		if (!channels.isEmpty()) {
			return channels.getFirst();
		}

		String normalizedChannelId = identifier.trim();
		for (int i = 0; i < normalizedChannelId.length(); i++) {
			if (!Character.isDigit(normalizedChannelId.charAt(i))) {
				LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_not_found", identifier));
				return null;
			}
		}

		TextChannel channel = jda.getTextChannelById(identifier);
		if (channel == null) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_not_found", identifier));
		}
		return channel;
	}

	private static String buildTopic(ChannelUpdateContext context) {
		JsonNode customMessages = I18nManager.getCustomMessages();
		return customMessages == null ? "" : buildTemplate(customMessages.path("channel_topics"), context, true);
	}

	private static String buildServerStatusChannelName(ChannelUpdateContext context) {
		JsonNode customMessages = I18nManager.getCustomMessages();
		return customMessages == null ? "" : buildTemplate(customMessages.path("voice_channels").path("server_status"), context, true);
	}

	private static String buildPlayerCountChannelName(ChannelUpdateContext context) {
		JsonNode customMessages = I18nManager.getCustomMessages();
		return customMessages == null ? "" : buildTemplate(customMessages.path("voice_channels").path("player_count"), context, false);
	}

	private static String buildTemplate(JsonNode node, ChannelUpdateContext context, boolean useModeKeyWhenOnline) {
		String template;
		if (context.onlineServerCount() == 0) {
			template = node.path("all_servers_offline").asString("");
		} else if (useModeKeyWhenOnline) {
			template = node.path("at_least_one_server_online").path(ModeManager.getMode().templateKey()).asString("");
		} else {
			template = node.path("at_least_one_server_online").asString("");
		}

		return applyPlaceholders(template, context);
	}

	private static String applyPlaceholders(String template, ChannelUpdateContext context) {
		if (template == null || template.isBlank()) {
			return "";
		}

		return template
				.replace("{online_player_count}", String.valueOf(context.onlinePlayerCount()))
				.replace("{max_player_count}", String.valueOf(context.maxPlayerCount()))
				.replace("{players_ever_joined}", String.valueOf(context.playersEverJoined()))
				.replace("{online_server_count}", String.valueOf(context.onlineServerCount()))
				.replace("{online_server_list}", context.onlineServerList())
				.replace("{server_started_time}", String.valueOf(context.serverStartedTime()))
				.replace("{last_update_time}", String.valueOf(context.lastUpdateTime()));
	}

	private static boolean isAllUpdateDisabled() {
		// Shutdown may run after configuration validation failed.
		return !ConfigManager.getBoolean("channel_updating.channel_topic_updating.enable", false)
				&& !ConfigManager.getBoolean("channel_updating.voice_channel_updating.enable", false);
	}

	private static boolean isJdaUnavailable(JDA jda) {
		return jda == null || jda.getStatus() == JDA.Status.SHUTTING_DOWN || jda.getStatus() == JDA.Status.SHUTDOWN;
	}

	private static ChannelUpdateContext emptyContext(long nowEpochSeconds) {
		return new ChannelUpdateContext(nowEpochSeconds, 0, 0, 0, 0, "", 0);
	}

	static void shutdown() {
		synchronized (ChannelUpdateManager.class) {
			if (channelUpdateTask != null) {
				channelUpdateTask.cancel(false);
				channelUpdateTask = null;
			}
			if (channelUpdateExecutor != null) {
				ExecutorServiceUtils.shutdownAnExecutor(channelUpdateExecutor);
				channelUpdateExecutor = null;
			}
		}
	}

	/** Server totals and timestamps captured for a single update. */
	private record ChannelUpdateContext(
			long lastUpdateTime,
			int onlinePlayerCount,
			int maxPlayerCount,
			int playersEverJoined,
			int onlineServerCount,
			String onlineServerList,
			long serverStartedTime
	) {
	}
}
