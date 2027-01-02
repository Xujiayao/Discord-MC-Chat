package com.xujiayao.discord_mc_chat.server.discord;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.Mode;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager;
import com.xujiayao.discord_mc_chat.server.message.DiscordMessageParser;
import com.xujiayao.discord_mc_chat.server.message.MessageTemplateRenderer;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import com.xujiayao.discord_mc_chat.utils.StringUtils;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.emoji.RichCustomEmoji;
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.ChunkingFilter;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Manages the active JDA session and routes Discord events and outgoing messages.
 *
 * @author Xujiayao
 */
public final class DiscordManager {

	private static final int CONSOLE_FORWARDING_CHUNK_LIMIT = 1800;
	private static final int CONSOLE_FORWARDING_INLINE_LIMIT = 1200;

	public static final String STANDALONE_CONSOLE_NAME = "DMCC";
	private static volatile DiscordDelivery delivery = new DiscordDelivery(null);
	private static final long PLAYER_COMMAND_RATE_LIMIT_WINDOW_NANOS = Duration.ofSeconds(10).toNanos();
	private static final int PLAYER_COMMAND_RATE_LIMIT_MAX_MESSAGES = 10;
	private static final Object PLAYER_COMMAND_RATE_LIMIT_LOCK = new Object();
	private static final Deque<Long> PLAYER_COMMAND_RATE_LIMIT_TIMESTAMPS = new ArrayDeque<>();

	private static volatile DiscordEntities entities = new DiscordEntities();
	private static final BoundedCache<String, Pattern> CONSOLE_FILTER_PATTERNS = new BoundedCache<>(256, null);
	private static final Set<String> CONSOLE_FORWARDING_DISABLED_CLIENTS = ConcurrentHashMap.newKeySet();
	private static final Pattern EMOJI_ALIAS_PATTERN = Pattern.compile("(:[^:]+:)");
	private static volatile JDA jda;
	// Pin by ID for the lifetime of this hub, including reconnects and display directory updates.
	private static volatile PlayerChatBinding playerChat = PlayerChatBinding.DISABLED;

	private DiscordManager() {
	}

	public static boolean init() {
		clearCaches();

		String token = ConfigManager.getString("discord.bot.token");
		if (token.isBlank()) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.token_missing"));
			return false;
		}

		try (ExecutorService executor = Executors.newCachedThreadPool(ExecutorServiceUtils.newThreadFactory("DMCC-DiscordInit"))) {
			try {
				CompletableFuture<Void> readyFuture = CompletableFuture.runAsync(() -> {
					ExecutorService eventExecutor = Executors.newSingleThreadExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-DiscordEvent"));
					ExecutorService callbackExecutor = Executors.newCachedThreadPool(ExecutorServiceUtils.newThreadFactory("DMCC-DiscordCallback"));
					try {
						JDABuilder builder = JDABuilder.createDefault(token)
								.enableIntents(
										GatewayIntent.MESSAGE_CONTENT,
										GatewayIntent.GUILD_MEMBERS,
										GatewayIntent.GUILD_MESSAGE_REACTIONS
								)
								.setMemberCachePolicy(MemberCachePolicy.ALL)
								.setEventPool(eventExecutor, true)
								.setCallbackPool(callbackExecutor, true)
								.addEventListeners(new DiscordEventHandler());

						// Full nickname reconciliation requires member chunks even with MemberCachePolicy.ALL.
						if (ConfigManager.getBoolean("account_linking.nickname_sync.enable", false)) {
							builder.setChunkingFilter(ChunkingFilter.ALL);
						}

						jda = builder.build();
						jda.awaitReady();
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new CompletionException(e);
					} catch (RuntimeException e) {
						// If build() fails before JDA takes ownership of executors, shut them down to avoid leaks
						eventExecutor.shutdownNow();
						callbackExecutor.shutdownNow();
						throw e;
					}
				}, executor);

				CompletableFuture<Void> checkFuture = CompletableFuture.runAsync(() -> {
					if (!readyFuture.isDone()) {
						LOGGER.warn(I18nManager.getDmccTranslation("discord.manager.waiting_ready"));
					}
				}, CompletableFuture.delayedExecutor(5, TimeUnit.SECONDS, executor));

				readyFuture.join();
				checkFuture.cancel(false);

				LOGGER.info(I18nManager.getDmccTranslation("discord.manager.ready", jda.getSelfUser().getAsTag()));
			} catch (Exception e) {
				LOGGER.error(I18nManager.getDmccTranslation("discord.manager.init_interrupted"), e);
				return false;
			}

			if (jda == null || jda.getStatus() != JDA.Status.CONNECTED) {
				return false;
			}
			delivery = new DiscordDelivery(jda);

			try {
				List<CommandData> commands = new ArrayList<>();
				commands.add(Commands.slash("help", I18nManager.getDmccTranslation("commands.help.description")));
				commands.add(Commands.slash("info", I18nManager.getDmccTranslation("commands.info.description")));
				commands.add(Commands.slash("log", I18nManager.getDmccTranslation("commands.log.description"))
						.addOption(OptionType.STRING, "file", I18nManager.getDmccTranslation("commands.log.args_desc.file"), true, true));
				commands.add(Commands.slash("reload", I18nManager.getDmccTranslation("commands.reload.description")));
				commands.add(Commands.slash("update", I18nManager.getDmccTranslation("commands.update.description")));

				if (ModeManager.getMode() == Mode.STANDALONE) {
					commands.add(Commands.slash("console", I18nManager.getDmccTranslation("commands.console.description"))
							.addOption(OptionType.STRING, "at", I18nManager.getDmccTranslation("commands.console.args_desc.at"), true, true)
							.addOption(OptionType.STRING, "command", I18nManager.getDmccTranslation("commands.console.args_desc.command"), true, true));
					commands.add(Commands.slash("execute", I18nManager.getDmccTranslation("commands.execute.description"))
							.addOption(OptionType.STRING, "at", I18nManager.getDmccTranslation("commands.execute.args_desc.at"), true, true)
							.addOption(OptionType.STRING, "command", I18nManager.getDmccTranslation("commands.execute.args_desc.command"), true, true));
					commands.add(Commands.slash("shutdown", I18nManager.getDmccTranslation("commands.shutdown.description")));
				} else {
					// single_server mode: /console <command> (no "at" parameter)
					commands.add(Commands.slash("console", I18nManager.getDmccTranslation("commands.console.description"))
							.addOption(OptionType.STRING, "command", I18nManager.getDmccTranslation("commands.console.args_desc.command"), true, true));
					commands.add(Commands.slash("stats", I18nManager.getDmccTranslation("commands.stats.description"))
							.addOption(OptionType.STRING, "type", I18nManager.getDmccTranslation("commands.stats.args_desc.type"), true, true)
							.addOption(OptionType.STRING, "stat", I18nManager.getDmccTranslation("commands.stats.args_desc.stat"), true, true));
					commands.add(Commands.slash("whitelist", I18nManager.getDmccTranslation("commands.whitelist.description"))
							.addOption(OptionType.STRING, "player", I18nManager.getDmccTranslation("commands.whitelist.args_desc.player"), true));
				}

				commands.add(Commands.slash("link", I18nManager.getDmccTranslation("commands.link.description"))
						.addOption(OptionType.STRING, "code", I18nManager.getDmccTranslation("commands.link.args_desc.code"), false));
				commands.add(Commands.slash("unlink", I18nManager.getDmccTranslation("commands.unlink.description")));
				commands.add(Commands.slash("links", I18nManager.getDmccTranslation("commands.links.description")));

				CompletableFuture<List<Command>> updateFuture = jda.updateCommands().addCommands(commands).submit();
				CompletableFuture<Void> checkFuture = CompletableFuture.runAsync(() -> {
					if (!updateFuture.isDone()) {
						LOGGER.warn(I18nManager.getDmccTranslation("discord.manager.registering_commands"));
					}
				}, CompletableFuture.delayedExecutor(5, TimeUnit.SECONDS, executor));

				updateFuture.join();
				checkFuture.cancel(false);

				LOGGER.info(I18nManager.getDmccTranslation("discord.manager.commands_success"));

				NicknameSyncManager.start();
				NicknameSyncManager.sweepAll();
				playerChat = resolvePlayerChat(jda, ConfigManager.getString("discord.chat_channel", ""));
				return true;
			} catch (Exception e) {
				LOGGER.error(I18nManager.getDmccTranslation("discord.manager.commands_failed"), e);
			}
		}

		return false;
	}

	public static DiscordStatusInfo getStatusInfo() {
		JDA api = jda;
		if (api == null) return null;

		long restPing = -1;
		try {
			restPing = api.getRestPing().complete();
		} catch (RuntimeException ignored) {
			// Gateway metrics are still useful during a REST outage.
		}
		if (api != jda) return null;
		return new DiscordStatusInfo(
				api.getStatus().toString(),
				api.getSelfUser().getAsTag(),
				api.getGatewayPing(),
				restPing
		);
	}

	static JDA getJda() {
		return jda;
	}

	/** Blocking lookup for the command worker. */
	public static String resolveDiscordUserName(String discordId) {
		return resolveDiscordUserNameAsync(discordId).join();
	}

	public static CompletableFuture<String> resolveDiscordUserNameAsync(String discordId) {
		return DiscordEntities.userName(jda, discordId);
	}

	public static User retrieveUser(String discordId) {
		return entities.user(jda, discordId);
	}

	public static Member retrieveMember(String discordId) {
		return entities.member(jda, discordId);
	}

	public static Member cachedMember(String id) {
		return DiscordEntities.cachedMember(jda, id);
	}

	public static List<Member> getAllMembers() {
		return DiscordEntities.members(jda);
	}

	public static List<Role> getAllRoles() {
		return DiscordEntities.roles(jda);
	}

	public static List<String> getDiscordIdsByRoleId(String roleId) {
		return DiscordEntities.roleMembers(jda, roleId);
	}

	public static List<RichCustomEmoji> getAllCustomEmojis() {
		return DiscordEntities.emojis(jda);
	}

	static final String CHAT_CHANNEL = "{chat_channel}";

	/** A read-only channel can still supply incoming events. */
	record PlayerChatBinding(String id, boolean writable) {
		static final PlayerChatBinding DISABLED = new PlayerChatBinding("", false);

		String destination() {
			return writable ? id : "";
		}

		boolean accepts(String channelId) {
			return !id.isEmpty() && id.equals(channelId);
		}
	}

	public static String playerChatChannelId() {
		return ConfigManager.getBoolean("broadcasts.minecraft_to_discord.player.chat", false) ? playerChat.destination() : "";
	}

	static boolean isPlayerChatSource(JDA source, String channelId) {
		return playerChat.accepts(channelId) && source == jda;
	}

	static PlayerChatBinding resolvePlayerChat(JDA api, String configured) {
		String target = configured.trim();
		if (target.isEmpty()) return PlayerChatBinding.DISABLED;

		TextChannel channel;
		if (target.chars().allMatch(Character::isDigit)) {
			// Never fall back to a numeric *name*, even if the selected ID no longer exists.
			try {
				channel = api.getTextChannelById(target);
			} catch (IllegalArgumentException invalidId) {
				channel = null;
			}
		} else {
			List<TextChannel> matches = api.getTextChannelsByName(target, true);
			if (matches.size() > 1) {
				LOGGER.error(I18nManager.getDmccTranslation("discord.manager.player_chat_ambiguous", target));
				return PlayerChatBinding.DISABLED;
			}
			channel = matches.isEmpty() ? null : matches.getFirst();
		}
		if (channel == null) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_not_found", target));
			return PlayerChatBinding.DISABLED;
		}
		if (!channel.canTalk()) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_cannot_talk", target));
			return new PlayerChatBinding(channel.getId(), false);
		}
		return new PlayerChatBinding(channel.getId(), true);
	}

	static TextChannel playerChatChannel() {
		return writableChannel(playerChatChannelId());
	}

	private static TextChannel writableChannel(String id) {
		JDA api = jda;
		if (id.isEmpty() || api == null || api.getStatus() != JDA.Status.CONNECTED) return null;
		TextChannel channel = api.getTextChannelById(id);
		return channel != null && channel.canTalk() ? channel : null;
	}

	static TextChannel chatTopicChannel(JDA api) {
		String id = playerChat.id();
		return api == jda && !id.isEmpty() ? api.getTextChannelById(id) : null;
	}

	/** Other events can reuse the pinned channel even when player chat is inbound only. */
	private static TextChannel eventChannel(String target) {
		if (target.isBlank()) return null;
		return CHAT_CHANNEL.equals(target.trim()) ? writableChannel(playerChat.destination()) : getTextChannel(target);
	}

	private static TextChannel broadcastChannel(String channelNode) {
		return eventChannel(ConfigManager.getString("broadcasts.minecraft_to_discord." + channelNode, ""));
	}

	public static void sendPublicPlayerChat(String clientName, String channelId, Map<String, String> placeholders) {
		TextChannel channel = playerChatChannel();
		if (channel != null && channel.getId().equals(channelId)) sendUserMessage(clientName, channel, placeholders);
	}

	/**
	 * Sends a Minecraft user message using the configured style template; {@code channelNode} is a config node under
	 * {@code broadcasts.minecraft_to_discord} and {@code placeholders} feed the selected message template.
	 */
	public static void sendMinecraftUserMessage(String clientName, String channelNode, Map<String, String> placeholders) {
		TextChannel channel = broadcastChannel(channelNode);
		if (channel == null) {
			return;
		}
		if ("player.command".equals(channelNode) && !tryAcquirePlayerCommandRateLimitPermit()) {
			return;
		}
		var values = new HashMap<>(placeholders);
		delivery.enqueue(() -> sendUserMessage(clientName, channel, values));
	}

	private static void sendUserMessage(String clientName, TextChannel channel, Map<String, String> placeholders) {
		try {
			JsonNode node = I18nManager.getCustomMessages().path("minecraft_to_discord").path("user_message");
			if (node.isMissingNode() || node.isNull()) {
				return;
			}

			String mode = ModeManager.getMode().templateKey();
			boolean fakeUserStyle = ConfigManager.getBoolean("discord.webhook.enable_fake_user_style");

			String contentTemplate = node.path("disabled_fake_user_style").path(mode).asString("<{display_name}> {message}");
			String content = MessageTemplateRenderer.expand(contentTemplate, placeholders);

			for (String line : content.split("\n")) {
				LOGGER.info(sanitizeLineForLogging(line));
			}

			if (fakeUserStyle) {
				JsonNode styleNode = node.path("enabled_fake_user_style").path(mode);
				String usernameTemplate = styleNode.path("username").asString("{display_name}");
				contentTemplate = styleNode.path("content").asString("{message}");

				// Language-neutral marker matching the <name> style used in-game.
				String emptyDisplayName = "<>";
				Map<String, String> usernamePlaceholders = placeholders;
				String displayName = placeholders.get("display_name");
				if (displayName == null || displayName.isBlank()) {
					usernamePlaceholders = new HashMap<>(placeholders);
					usernamePlaceholders.put("display_name", emptyDisplayName);
				}
				String username = StringUtils.blankToDefault(MessageTemplateRenderer.expand(usernameTemplate, usernamePlaceholders),
						emptyDisplayName);
				content = MessageTemplateRenderer.expand(contentTemplate, placeholders);

				String avatarUrl = resolveWebhookAvatarUrl(clientName, placeholders);
				delivery.webhook(channel, username, avatarUrl, content);
			} else {
				sendToChannelOrWebhook(channel, clientName, content);
			}
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.broadcast_failed", e.getLocalizedMessage()), e);
		}
	}

	/**
	 * Sends as the client's webhook identity in standalone mode, as the bot user otherwise.
	 */
	private static void sendToChannelOrWebhook(TextChannel channel, String clientName, String content) {
		if (ModeManager.getMode() == Mode.STANDALONE) {
			delivery.webhook(channel, clientName, getClientAvatarUrl(clientName), content);
		} else {
			// This destination was already resolved. Reinterpreting its ID as a name can redirect a chat line.
			sendBotMessage(channel, content);
		}
	}

	private static boolean tryAcquirePlayerCommandRateLimitPermit() {
		long now = System.nanoTime();
		synchronized (PLAYER_COMMAND_RATE_LIMIT_LOCK) {
			while (!PLAYER_COMMAND_RATE_LIMIT_TIMESTAMPS.isEmpty()
					&& now - PLAYER_COMMAND_RATE_LIMIT_TIMESTAMPS.peekFirst() >= PLAYER_COMMAND_RATE_LIMIT_WINDOW_NANOS) {
				PLAYER_COMMAND_RATE_LIMIT_TIMESTAMPS.removeFirst();
			}

			if (PLAYER_COMMAND_RATE_LIMIT_TIMESTAMPS.size() >= PLAYER_COMMAND_RATE_LIMIT_MAX_MESSAGES) {
				return false;
			}

			PLAYER_COMMAND_RATE_LIMIT_TIMESTAMPS.addLast(now);
			return true;
		}
	}

	/**
	 * Sends an already-formatted Minecraft system message; {@code channelNode} is a config node under
	 * {@code broadcasts.minecraft_to_discord}.
	 */
	public static void sendMinecraftSystemMessage(String clientName, String channelNode, String message) {
		TextChannel channel = broadcastChannel(channelNode);
		if (channel == null) {
			return;
		}

		delivery.enqueue(() -> {
			boolean standaloneMode = ModeManager.getMode() == Mode.STANDALONE;
			for (String line : message.split("\n")) {
				String sanitized = sanitizeLineForLogging(line);
				if (standaloneMode) LOGGER.info("[{}] {}", clientName, sanitized);
				else LOGGER.info(sanitized);
			}
			sendToChannelOrWebhook(channel, clientName, message);
		});
	}

	public static void sendConsoleForwardedBatchMessage(String clientName, List<String> lines) {
		if (!ConfigManager.getBoolean("console_forwarding.enable") || lines == null || lines.isEmpty()) {
			return;
		}
		if (CONSOLE_FORWARDING_DISABLED_CLIENTS.contains(clientName)) {
			return;
		}

		String channelIdentifier = resolveConsoleChannel(clientName);
		if (channelIdentifier.isBlank()) {
			return;
		}

		TextChannel channel = getTextChannel(channelIdentifier);
		if (channel == null) {
			CONSOLE_FORWARDING_DISABLED_CLIENTS.add(clientName);
			return;
		}

		var batch = new ArrayList<>(lines);
		delivery.enqueue(() -> forEachConsoleChunk(batch, chunk -> sendToChannelOrWebhook(channel, clientName, chunk)));
	}

	public static void sendConsoleForwardingStatusMessage(String clientName, boolean started) {
		if (!ConfigManager.getBoolean("console_forwarding.enable")) {
			return;
		}
		if (started) {
			CONSOLE_FORWARDING_DISABLED_CLIENTS.remove(clientName);
		}
		if (jda == null || jda.getStatus() == JDA.Status.SHUTTING_DOWN || jda.getStatus() == JDA.Status.SHUTDOWN) {
			return;
		}

		String channelIdentifier = resolveConsoleChannel(clientName);
		if (channelIdentifier.isBlank()) {
			return;
		}

		TextChannel channel = getTextChannel(channelIdentifier);
		if (channel == null) {
			CONSOLE_FORWARDING_DISABLED_CLIENTS.add(clientName);
			return;
		}

		String message = buildConsoleForwardingStatusMessage(started ? "started" : "stopped", clientName);
		if (message.isBlank()) {
			return;
		}

		delivery.enqueue(() -> {
			if (ModeManager.getMode() == Mode.STANDALONE) {
				delivery.webhookSync(channel, clientName, getClientAvatarUrl(clientName), message);
			} else {
				delivery.bot(channel, message, true);
			}
		});
	}

	/**
	 * Resolves which server should run /console when a message is sent in a console forwarding channel; returns
	 * {@code null} when the channel is not configured for console forwarding.
	 */
	public static String resolveConsoleTargetServer(String channelId, String channelName) {
		if (!ConfigManager.getBoolean("console_forwarding.enable")) {
			return null;
		}

		if (ModeManager.getMode() == Mode.STANDALONE) {
			JsonNode channels = ConfigManager.getConfigNode("console_forwarding.channels");
			if (!channels.isArray()) {
				return null;
			}
			for (int i = 0; i < channels.size(); i++) {
				JsonNode node = channels.get(i);
				String server = node.path("server").asString("").trim();
				String configuredChannel = node.path("channel").asString("").trim();
				String configPath = "console_forwarding.channels[" + i + "]";
				if (server.isBlank()) {
					LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_identifier_missing", configPath + ".server"));
					continue;
				}
				if (configuredChannel.isBlank()) {
					LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_identifier_missing", configPath + ".channel"));
					continue;
				}
				if (matchesChannelIdentifier(configuredChannel, channelId, channelName)) {
					return server;
				}
			}
			return null;
		}

		String configured = ConfigManager.getString("console_forwarding.channel", "");
		if (configured.isBlank()) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_identifier_missing", "console_forwarding.channel"));
			return null;
		}
		return matchesChannelIdentifier(configured, channelId, channelName) ? "Internal" : null;
	}

	private static String resolveConsoleChannel(String clientName) {
		if (ModeManager.getMode() == Mode.STANDALONE) {
			JsonNode channels = ConfigManager.getConfigNode("console_forwarding.channels");
			if (!channels.isArray()) {
				return "";
			}
			for (JsonNode node : channels) {
				if (clientName.equals(node.path("server").asString(""))) {
					return node.path("channel").asString("");
				}
			}
			return "";
		}

		return ConfigManager.getString("console_forwarding.channel", "");
	}

	private static String buildConsoleForwardingStatusMessage(String key, String clientName) {
		JsonNode customMessages = I18nManager.getCustomMessages();
		if (customMessages == null) {
			return "";
		}

		JsonNode statusNode = customMessages.path("console_forwarding").path(key);
		if (statusNode.isMissingNode() || statusNode.isNull()) {
			return "";
		}

		String mode = ModeManager.getMode().templateKey();
		String template = statusNode.path(mode).asString(statusNode.asString(""));
		if (template.isBlank()) {
			return "";
		}

		return template.replace("{server}", clientName == null ? "" : clientName);
	}

	private static boolean matchesChannelIdentifier(String configuredChannel, String channelId, String channelName) {
		if (configuredChannel == null || configuredChannel.isBlank()) {
			return false;
		}
		return configuredChannel.equals(channelId) || configuredChannel.equalsIgnoreCase(channelName);
	}

	private static String applySensitiveRedaction(String message) {
		String output = message;
		JsonNode regexList = ConfigManager.getConfigNode("console_forwarding.filter_regex");
		if (!regexList.isArray()) {
			return output;
		}

		for (JsonNode node : regexList) {
			if (node == null || !node.isString()) {
				continue;
			}
			String regex = node.asString("");
			if (regex.isBlank()) {
				continue;
			}
			try {
				output = consoleFilterPattern(regex).matcher(output).replaceAll("redacted");
			} catch (PatternSyntaxException e) {
				LOGGER.warn(I18nManager.getDmccTranslation("discord.manager.invalid_console_filter_regex", regex));
			}
		}

		return output;
	}

	private static Pattern consoleFilterPattern(String regex) {
		Pattern pattern = CONSOLE_FILTER_PATTERNS.get(regex);
		if (pattern == null) {
			pattern = Pattern.compile(regex);
			CONSOLE_FILTER_PATTERNS.put(regex, pattern);
		}
		return pattern;
	}

	private static List<String> formatConsoleLinePartsForDiscord(String rawLine) {
		String line = applySensitiveRedaction(rawLine == null ? "" : rawLine)
				.replace("\r", " ")
				.replace("\n", " ")
				.replace("`", "'");
		if (line.isBlank()) {
			return List.of();
		}

		List<String> result = new ArrayList<>();
		int index = 0;
		while (index < line.length()) {
			int end = Math.min(index + CONSOLE_FORWARDING_INLINE_LIMIT, line.length());
			result.add("`" + line.substring(index, end) + "`");
			index = end;
		}
		return result;
	}

	/**
	 * Sends Standalone DMCC's own console lines to console_forwarding.channel_for_standalone.
	 *
	 * @return false when the configured channel could not be resolved (forwarding should stop until reload)
	 */
	public static boolean sendStandaloneConsoleBatch(List<String> lines) {
		if (ModeManager.getMode() != Mode.STANDALONE || lines == null || lines.isEmpty()) {
			return true;
		}

		String channelIdentifier = ConfigManager.getString("console_forwarding.channel_for_standalone", "");
		if (channelIdentifier.isBlank()) {
			return true;
		}

		TextChannel channel = getTextChannel(channelIdentifier);
		if (channel == null) {
			return false;
		}

		DiscordDelivery sender = delivery;
		String avatar = getClientAvatarUrl(STANDALONE_CONSOLE_NAME);
		forEachConsoleChunk(lines, chunk -> sender.console(channel, STANDALONE_CONSOLE_NAME, avatar, chunk));
		return !sender.consoleFailed();
	}

	private static void forEachConsoleChunk(List<String> lines, Consumer<String> send) {
		StringBuilder batch = new StringBuilder();
		for (String rawLine : lines) {
			for (String line : formatConsoleLinePartsForDiscord(rawLine)) {
				if (!batch.isEmpty() && batch.length() + line.length() + 1 > CONSOLE_FORWARDING_CHUNK_LIMIT) {
					send.accept(batch.toString());
					batch.setLength(0);
				}
				if (!batch.isEmpty()) {
					batch.append("\n");
				}
				batch.append(line);
			}
		}

		if (!batch.isEmpty()) {
			send.accept(batch.toString());
		}
	}

	public static boolean hasStandaloneConsoleSendFailed() {
		return delivery.consoleFailed();
	}

	/**
	 * Sends the started/stopped notice for the Standalone DMCC console channel.
	 *
	 * @return false when the configured channel could not be resolved
	 */
	public static boolean sendStandaloneConsoleStatusMessage(boolean started) {
		if (ModeManager.getMode() != Mode.STANDALONE
				|| !ConfigManager.getBoolean("console_forwarding.enable", false)) {
			return true;
		}

		String channelIdentifier = ConfigManager.getString("console_forwarding.channel_for_standalone", "");
		if (channelIdentifier.isBlank()) {
			return true;
		}

		if (jda == null || jda.getStatus() == JDA.Status.SHUTTING_DOWN || jda.getStatus() == JDA.Status.SHUTDOWN) {
			return false;
		}

		TextChannel channel = getTextChannel(channelIdentifier);
		if (channel == null) {
			return false;
		}

		String message = buildConsoleForwardingStatusMessage(started ? "started" : "stopped", STANDALONE_CONSOLE_NAME);
		if (message.isBlank()) {
			return true;
		}

		try {
			delivery.webhookSync(channel, STANDALONE_CONSOLE_NAME, getClientAvatarUrl(STANDALONE_CONSOLE_NAME), message);
			return true;
		} catch (RejectedExecutionException ignored) {
			return false;
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.broadcast_failed", e.getLocalizedMessage()), e);
			return false;
		}
	}

	/**
	 * @return whether the given channel is the Standalone DMCC console channel
	 */
	public static boolean isStandaloneConsoleChannel(String channelId, String channelName) {
		if (ModeManager.getMode() != Mode.STANDALONE) {
			return false;
		}
		String configured = ConfigManager.getString("console_forwarding.channel_for_standalone", "");
		return matchesChannelIdentifier(configured, channelId, channelName);
	}

	private static String sanitizeLineForLogging(String line) {
		// Escape underscores in :emoji: to prevent being treated as Markdown formatting
		line = EMOJI_ALIAS_PATTERN.matcher(line).replaceAll(m -> m.group().replace("_", "\\\\_"));
		return MarkdownSanitizer.sanitize(line).replace("\\_", "_");
	}

	private static String resolveWebhookAvatarUrl(String clientName, Map<String, String> placeholders) {
		String playerUuid = placeholders.getOrDefault("player_uuid", "");
		if (playerUuid.isBlank()) {
			return getClientAvatarUrl(clientName);
		}

		if (ConfigManager.getBoolean("account_linking.discord_user_avatar_for_webhooks")) {
			String discordId = LinkedAccountManager.getDiscordIdByMinecraftUuid(playerUuid);
			if (discordId != null && !discordId.isBlank()) {
				User user = retrieveUser(discordId);
				if (user != null) {
					String avatar = user.getEffectiveAvatarUrl();
					if (!avatar.isBlank()) {
						return avatar;
					}
				}
			}
		}

		String avatarTemplate = ConfigManager.getString("discord.webhook.avatar_url", "https://mc-heads.net/avatar/{player_name}");
		return MessageTemplateRenderer.expand(avatarTemplate, placeholders);
	}

	public static void sendBotMessage(String channelIdentifier, String content) {
		sendBotMessage(getTextChannel(channelIdentifier), content);
	}

	private static void sendBotMessage(TextChannel channel, String content) {
		delivery.bot(channel, content, false);
	}

	public static void sendUpdateMessage(String content) {
		String primary = ConfigManager.getString("check_for_updates.channel", "").trim();
		TextChannel channel = eventChannel(primary);
		if (channel == null && !CHAT_CHANNEL.equals(primary)) channel = eventChannel(CHAT_CHANNEL);
		sendBotMessage(channel, content);
	}

	private static String getClientAvatarUrl(String clientName) {
		var server = ConfigManager.servers().find(clientName);
		return server != null && !server.avatarUrl().isBlank() ? server.avatarUrl() : jda.getSelfUser().getEffectiveAvatarUrl();
	}

	public static void sendExecuteResultViaWebhook(String channelIdentifier, String clientName, String message) {
		TextChannel channel = getTextChannel(channelIdentifier);
		if (channel == null) return;

		try {
			String avatarUrl = getClientAvatarUrl(clientName);
			for (String block : CodeBlockMessageUtils.splitToCodeBlocks(message)) {
				delivery.webhook(channel, clientName, avatarUrl, block);
			}
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.broadcast_failed", e.getLocalizedMessage()), e);
		}
	}

	public static void sendExecuteResultWithFileViaWebhook(String channelIdentifier, String clientName, String message,
	                                                       byte[] fileData, String fileName) {
		TextChannel channel = getTextChannel(channelIdentifier);
		if (channel == null) return;

		try {
			String avatarUrl = getClientAvatarUrl(clientName);
			List<String> blocks = CodeBlockMessageUtils.splitToCodeBlocks(message);
			delivery.webhookFile(channel, clientName, avatarUrl, blocks.getFirst(), fileData, fileName);
			for (int i = 1; i < blocks.size(); i++) {
				delivery.webhook(channel, clientName, avatarUrl, blocks.get(i));
			}
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.broadcast_failed", e.getLocalizedMessage()), e);
		}
	}

	public static void clientBroadcast(String clientName, String channelNode, String lang, Map<String, String> placeholders) {
		TextChannel channel = broadcastChannel(channelNode);
		if (channel == null) return;

		var values = new HashMap<>(placeholders);
		delivery.enqueue(() -> {
			String message = MessageTemplateRenderer.minecraftEvent(lang, values);
			if (message.isBlank()) return;
			try {
				sendToChannelOrWebhook(channel, clientName, message);
				if (ModeManager.getMode() == Mode.STANDALONE) {
					for (String line : message.split("\n")) LOGGER.info("[{}] {}", clientName, sanitizeLineForLogging(line));
				}
			} catch (InsufficientPermissionException e) {
				String reason = I18nManager.getDmccTranslation("discord.manager.insufficient_permission", channel.getName(), e.getPermission().getName());
				LOGGER.error(I18nManager.getDmccTranslation("discord.manager.broadcast_failed", reason));
			}
		});
	}

	public static void sendMsptMonitoringMessage(String clientName, String message) {
		TextChannel channel = eventChannel(ConfigManager.getString("mspt_monitoring.channel", ""));
		if (channel == null) {
			return;
		}

		try {
			String logReadyMessage = DiscordMessageParser.formatDiscordTimestampsForPlainText(message);

			if (ModeManager.getMode() == Mode.STANDALONE) {
				String avatarUrl = getClientAvatarUrl(clientName);
				delivery.webhook(channel, clientName, avatarUrl, message);
				for (String line : logReadyMessage.split("\n")) {
					LOGGER.info(StringUtils.format("[{}] {}"), clientName, sanitizeLineForLogging(line));
				}
			} else {
				sendBotMessage(channel, message);
				for (String line : logReadyMessage.split("\n")) {
					LOGGER.info(sanitizeLineForLogging(line));
				}
			}
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.broadcast_failed", e.getLocalizedMessage()), e);
		}
	}

	private static TextChannel getTextChannel(String identifier) {
		if (jda == null || jda.getStatus() == JDA.Status.SHUTTING_DOWN || jda.getStatus() == JDA.Status.SHUTDOWN) {
			return null;
		}

		if (identifier == null || identifier.isBlank()) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_not_found", identifier));
			return null;
		}

		TextChannel tc;
		String normalizedIdentifier = identifier.trim();

		// Try search by name first; the first result wins, which is ambiguous when several channels share the name.
		List<TextChannel> channels = jda.getTextChannelsByName(normalizedIdentifier, true);
		if (!channels.isEmpty()) {
			tc = channels.getFirst();
		} else {
			// Try parsing as ID only when the identifier is a valid snowflake.
			boolean numericId = !normalizedIdentifier.isEmpty();
			for (int i = 0; i < normalizedIdentifier.length(); i++) {
				if (!Character.isDigit(normalizedIdentifier.charAt(i))) {
					numericId = false;
					break;
				}
			}

			if (!numericId) {
				LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_not_found", identifier));
				return null;
			}

			tc = jda.getTextChannelById(normalizedIdentifier);
			if (tc == null) {
				LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_not_found", identifier));
				return null;
			}
		}

		if (!tc.canTalk()) {
			LOGGER.error(I18nManager.getDmccTranslation("discord.manager.channel_cannot_talk", identifier));
			return null;
		}

		return tc;
	}

	public static void shutdown() {
		playerChat = PlayerChatBinding.DISABLED;
		BotPresenceManager.shutdown();
		ChannelUpdateManager.shutdown();
		NicknameSyncManager.shutdown();
		delivery.close();
		delivery = new DiscordDelivery(null);

		if (jda != null) {
			jda.shutdown();
			try {
				if (ConfigManager.getBoolean("shutdown.graceful_shutdown", true)) {
					jda.awaitShutdown(Duration.ofMinutes(10));
				} else {
					jda.awaitShutdown(Duration.ofSeconds(5));
				}
			} catch (Exception ignored) {
			}
			jda.shutdownNow();

			jda = null;
		}

		clearCaches();
	}

	private static void clearCaches() {
		playerChat = PlayerChatBinding.DISABLED;
		entities = new DiscordEntities();
		CONSOLE_FORWARDING_DISABLED_CLIENTS.clear();
		CONSOLE_FILTER_PATTERNS.clear();
	}

	/** Connection state and the last measured REST and gateway latencies. */
	public record DiscordStatusInfo(String status, String tag, long gatewayPingMillis, long restPingMillis) {
	}
}
