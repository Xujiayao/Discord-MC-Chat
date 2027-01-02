package com.xujiayao.discord_mc_chat.server.discord;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import com.xujiayao.discord_mc_chat.utils.MojangUtils;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Keeps Discord guild nicknames in sync with the account linking state.
 * <p>
 * Linked members always wear the rendered {@code account_linking.nickname_sync.template}, while unlinked
 * members always wear no nickname at all (their plain Discord username), which is what stops anyone from
 * impersonating another user by renaming themselves. A member whose nickname already matches is never
 * written to, so the steady state costs no REST calls.
 * <p>
 * All work runs on a dedicated single-thread executor: the Minecraft server thread is never blocked by
 * member loads, REST lookups or nickname writes, and the coordinator never blocks on JDA's event thread.
 * Every entry point funnels into {@link #syncForDiscordUser(String)} (linking, unlinking, guild join,
 * joining Minecraft), {@link #onMemberUpdated(String)} (a member changed something, debounced) or
 * {@link #sweepAll()} (startup/reload full scan). {@link #start()} additionally schedules a periodic
 * reconciliation of all linked users so a missed event or a transient REST failure can never leave a
 * nickname permanently out of sync.
 *
 * @author Xujiayao
 */
public final class NicknameSyncManager {

	// Coalesce gateway updates, including echoes of the bot's own nickname changes.
	private static final long DEBOUNCE_MILLIS = 1_500L;

	private static final long RECONCILE_INTERVAL_MINUTES = 5L;

	private static final long MEMBER_REST_TIMEOUT_SECONDS = 10L;
	private static final long MISSING_MEMBER_TTL_MILLIS = 60_000L;
	private static final Duration MEMBER_LOAD_TIMEOUT = Duration.ofSeconds(60);

	private static final int MAX_TRACKED_ENTRIES = 4096;

	// Discord member counts are approximate even after chunking.
	private static final int INCOMPLETE_MEMBER_FRACTION = 2;

	private static final String PLAYER_NAME_PLACEHOLDER = "{player_name}";
	private static final String EFFECTIVE_NAME_PLACEHOLDER = "{effective_name}";
	private static final String DISCORD_NAME_PLACEHOLDER = "{discord_name}";
	private static final String UNRESOLVED_NAME = "N/A";

	// Prefer names seen on the game server over older cached profile names.
	private static final Map<String, String> KNOWN_PLAYER_NAMES = new ConcurrentHashMap<>();

	// Back off after missing members and transient REST failures alike.
	private static final Map<String, Long> MISSING_MEMBER_UNTIL = new ConcurrentHashMap<>();

	private static final Map<String, ScheduledFuture<?>> PENDING_USER_SYNC = new ConcurrentHashMap<>();

	// Deduplicate warnings per reason and target until reset or eviction.
	private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

	private static ScheduledExecutorService executor;
	private static ScheduledFuture<?> reconcileTask;
	private static volatile boolean running;

	private NicknameSyncManager() {
	}

	/** Schedule periodic checks for linked users. */
	public static void start() {
		if (!isEnabled()) {
			return;
		}

		synchronized (NicknameSyncManager.class) {
			if (executor == null || executor.isShutdown()) {
				executor = Executors.newSingleThreadScheduledExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-NicknameSync"));
			}
			running = true;
			if (reconcileTask != null) {
				reconcileTask.cancel(false);
			}
			reconcileTask = executor.scheduleWithFixedDelay(() -> {
				try {
					reconcile();
				} catch (Exception e) {
					LOGGER.warn(I18nManager.getDmccTranslation("discord.nickname_sync.failed", e.toString()));
				}
			}, RECONCILE_INTERVAL_MINUTES, RECONCILE_INTERVAL_MINUTES, TimeUnit.MINUTES);
		}
	}

	/** Queue a full scan of all guilds at startup or reload. */
	public static void sweepAll() {
		if (!isEnabled()) {
			return;
		}
		submit(NicknameSyncManager::beginSweep);
	}

	/** Reconcile this user across shared guilds, clearing their nickname if unlinked. */
	public static void syncForDiscordUser(String discordId) {
		if (discordId == null || !isEnabled()) {
			return;
		}

		submit(() -> {
			JDA jda = availableJda();
			if (jda == null) {
				return;
			}
			String template = template();
			if (template == null) {
				return;
			}
			syncUser(discordId, jda, template);
		});
	}

	/** Generic member updates include previously uncached members. Debounce by user. */
	public static void onMemberUpdated(String discordId) {
		if (discordId == null || !isEnabled() || !running) {
			return;
		}

		synchronized (PENDING_USER_SYNC) {
			ScheduledFuture<?> previous = PENDING_USER_SYNC.remove(discordId);
			if (previous != null) {
				previous.cancel(false);
			}

			try {
				PENDING_USER_SYNC.put(discordId, getOrCreateExecutor().schedule(() -> {
					PENDING_USER_SYNC.remove(discordId);
					try {
						JDA jda = availableJda();
						if (jda == null) {
							return;
						}
						String template = template();
						if (template == null) {
							return;
						}
						syncUser(discordId, jda, template);
					} catch (Exception e) {
						LOGGER.warn(I18nManager.getDmccTranslation("discord.nickname_sync.failed", e.toString()));
					}
				}, DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS));
			} catch (RejectedExecutionException e) {
				LOGGER.warn(I18nManager.getDmccTranslation("discord.nickname_sync.failed", e.toString()));
			}
		}
	}

	/** A join invalidates the guild-specific negative cache immediately. */
	public static void onMemberJoined(String guildId, String discordId) {
		if (guildId != null && discordId != null) {
			MISSING_MEMBER_UNTIL.remove(guildId + ":" + discordId);
		}
		syncForDiscordUser(discordId);
	}

	/** Remember the latest player name reported during login or linking. */
	public static void rememberPlayerName(String uuid, String name) {
		if (uuid == null || uuid.isBlank() || name == null || name.isBlank()) {
			return;
		}
		if (KNOWN_PLAYER_NAMES.size() > MAX_TRACKED_ENTRIES) {
			KNOWN_PLAYER_NAMES.clear();
		}
		KNOWN_PLAYER_NAMES.put(uuid, name);
	}

	public static void shutdown() {
		running = false;
		synchronized (NicknameSyncManager.class) {
			if (reconcileTask != null) {
				reconcileTask.cancel(false);
				reconcileTask = null;
			}
			if (executor != null) {
				ExecutorServiceUtils.shutdownAnExecutor(executor);
				executor = null;
			}
		}

		PENDING_USER_SYNC.values().forEach(future -> future.cancel(false));
		PENDING_USER_SYNC.clear();
		KNOWN_PLAYER_NAMES.clear();
		MISSING_MEMBER_UNTIL.clear();
		WARNED.clear();
	}

	private static void beginSweep() {
		JDA jda = availableJda();
		if (jda == null) {
			return;
		}
		String template = template();
		if (template == null) {
			return;
		}

		List<Guild> incomplete = new ArrayList<>();
		for (Guild guild : jda.getGuilds()) {
			if (needsMemberLoad(guild)) {
				incomplete.add(guild);
			}
		}

		if (incomplete.isEmpty()) {
			runSweep(jda, template);
			return;
		}

		AtomicInteger remaining = new AtomicInteger(incomplete.size());
		for (Guild guild : incomplete) {
			try {
				guild.loadMembers()
						.setTimeout(MEMBER_LOAD_TIMEOUT)
						.onSuccess(_ -> onMemberLoadFinished(remaining))
						.onError(error -> {
							warnOnce("member_load:" + guild.getId(), "discord.nickname_sync.member_load_failed",
									guild.getName(), String.valueOf(error.getMessage()));
							onMemberLoadFinished(remaining);
						});
			} catch (Exception e) {
				warnOnce("member_load:" + guild.getId(), "discord.nickname_sync.member_load_failed",
						guild.getName(), e.toString());
				onMemberLoadFinished(remaining);
			}
		}
	}

	private static void onMemberLoadFinished(AtomicInteger remaining) {
		if (remaining.decrementAndGet() == 0) {
			submit(NicknameSyncManager::sweepWithFreshState);
		}
	}

	private static void sweepWithFreshState() {
		JDA jda = availableJda();
		if (jda == null) {
			return;
		}
		String template = template();
		if (template == null) {
			return;
		}
		runSweep(jda, template);
	}

	private static void runSweep(JDA jda, String template) {
		int guildCount = 0;
		int checked = 0;
		int updated = 0;
		int skipped = 0;

		for (Guild guild : jda.getGuilds()) {
			guildCount++;
			if (!canManageNicknames(guild)) {
				continue;
			}

			int cached = guild.getMembers().size();
			int expectedCount = guild.getMemberCount();
			if (expectedCount > 0 && cached < expectedCount / INCOMPLETE_MEMBER_FRACTION) {
				warnOnce("members_incomplete:" + guild.getId(), "discord.nickname_sync.members_incomplete",
						guild.getName(), cached, expectedCount);
			}

			for (Member member : guild.getMembers()) {
				if (isUntouchable(member)) {
					continue;
				}
				checked++;
				switch (syncMember(guild, member, template, false)) {
					case UPDATED -> updated++;
					case SKIPPED -> skipped++;
					case UNCHANGED -> {
					}
				}
			}
		}

		LOGGER.info(I18nManager.getDmccTranslation("discord.nickname_sync.sweep_done", guildCount, checked, updated, skipped));
	}

	private static void reconcile() {
		if (!isEnabled()) {
			return;
		}
		JDA jda = availableJda();
		if (jda == null) {
			return;
		}
		String template = template();
		if (template == null) {
			return;
		}

		for (String discordId : new ArrayList<>(LinkedAccountManager.getAllLinks().keySet())) {
			syncUser(discordId, jda, template);
		}
	}

	private static void syncUser(String discordId, JDA jda, String template) {
		for (Guild guild : jda.getGuilds()) {
			if (!canManageNicknames(guild)) {
				continue;
			}

			Member member = resolveMember(guild, discordId);
			if (member == null || isUntouchable(member)) {
				continue;
			}

			syncMember(guild, member, template, true);
		}
	}

	private static SyncResult syncMember(Guild guild, Member member, String template, boolean announce) {
		List<LinkedAccountManager.LinkEntry> entries = LinkedAccountManager.getLinkEntriesByDiscordId(member.getId());
		String expected;
		if (entries.isEmpty()) {
			expected = null;
		} else {
			PlayerNameResolution playerName = resolvePlayerName(entries);
			if (playerName.name() == null) {
				warnOnce("name_unresolved:" + member.getId(), "discord.nickname_sync.name_unresolved",
						member.getUser().getName(), guild.getName(), playerName.failure());
				return SyncResult.SKIPPED;
			}

			expected = renderNickname(template, playerName.name(), member.getUser().getName());
			if (expected == null) {
				warnOnce("template", "discord.nickname_sync.template_invalid");
				return SyncResult.SKIPPED;
			}
		}

		if (Objects.equals(member.getNickname(), expected)) {
			// Check permissions only when a change is needed.
			return SyncResult.UNCHANGED;
		}

		if (!guild.getSelfMember().canInteract(member)) {
			warnOnce("cannot_manage_member:" + guild.getId() + ":" + member.getId(),
					"discord.nickname_sync.cannot_manage_member", guild.getName(), member.getUser().getName());
			return SyncResult.SKIPPED;
		}

		return applyNickname(guild, member, expected, announce) ? SyncResult.UPDATED : SyncResult.UNCHANGED;
	}

	private static boolean applyNickname(Guild guild, Member member, String expected, boolean announce) {
		if (Objects.equals(member.getNickname(), expected)) {
			return false;
		}

		try {
			member.modifyNickname(expected).queue(
					_ -> {
						if (announce) {
							LOGGER.info(I18nManager.getDmccTranslation("discord.nickname_sync.updated",
									member.getUser().getName(), guild.getName(), expected == null ? "" : expected));
						}
					},
					error -> warnOnce("update_failed:" + guild.getId() + ":" + member.getId() + ":" + error.getClass().getSimpleName(),
							"discord.nickname_sync.update_failed", member.getUser().getName(), guild.getName(),
							String.valueOf(error.getMessage())));
		} catch (Exception e) {
			// Hierarchy can change between the permission check and the write.
			warnOnce("update_failed:" + guild.getId() + ":" + member.getId() + ":" + e.getClass().getSimpleName(),
					"discord.nickname_sync.update_failed", member.getUser().getName(), guild.getName(), e.toString());
			return false;
		}
		return true;
	}

	private static Member resolveMember(Guild guild, String discordId) {
		Member member = guild.getMemberById(discordId);
		if (member != null) {
			return member;
		}

		String cacheKey = guild.getId() + ":" + discordId;
		Long missingUntil = MISSING_MEMBER_UNTIL.get(cacheKey);
		if (missingUntil != null && missingUntil > System.currentTimeMillis()) {
			return null;
		}

		try {
			Member retrieved = guild.retrieveMemberById(discordId)
					.timeout(MEMBER_REST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
					.complete();
			if (retrieved != null) {
				return retrieved;
			}
		} catch (ErrorResponseException e) {
			if (e.getErrorResponse() != ErrorResponse.UNKNOWN_MEMBER) {
				warnOnce("member_retrieve:" + cacheKey + ":" + e.getErrorResponse(),
						"discord.nickname_sync.member_retrieve_failed", guild.getName(),
						String.valueOf(e.getErrorResponse()));
			}
		} catch (Exception e) {
			// Apply the same retry delay as a missing member.
		}

		cacheMissingMember(cacheKey);
		return null;
	}

	private static void cacheMissingMember(String cacheKey) {
		if (MISSING_MEMBER_UNTIL.size() > MAX_TRACKED_ENTRIES) {
			MISSING_MEMBER_UNTIL.clear();
		}
		MISSING_MEMBER_UNTIL.put(cacheKey, System.currentTimeMillis() + MISSING_MEMBER_TTL_MILLIS);
	}

	/** Try linked accounts newest first, keeping the current nickname if no name resolves. */
	static PlayerNameResolution choosePlayerName(List<LinkedAccountManager.LinkEntry> entries,
	                                             Function<String, String> knownNameLookup,
	                                             BiFunction<String, String, MojangUtils.PlayerNameLookup> mojangLookup) {
		if (entries == null || entries.isEmpty()) {
			return new PlayerNameResolution(null, "no linked Minecraft account");
		}

		List<LinkedAccountManager.LinkEntry> sorted = new ArrayList<>(entries);
		sorted.sort(Comparator.comparingLong(LinkedAccountManager.LinkEntry::linkedAt).reversed());

		StringBuilder failures = new StringBuilder();
		for (LinkedAccountManager.LinkEntry entry : sorted) {
			if (entry == null || entry.minecraftUuid() == null || entry.minecraftUuid().isBlank()) {
				failures.append("<empty UUID>: invalid link entry; ");
				continue;
			}

			String uuid = entry.minecraftUuid();
			String knownName = knownNameLookup.apply(uuid);
			if (knownName != null && !knownName.isBlank()) {
				return new PlayerNameResolution(knownName, null);
			}

			if (entry.playerName() != null && !entry.playerName().isBlank()) {
				return new PlayerNameResolution(entry.playerName(), null);
			}

			MojangUtils.PlayerNameLookup lookup = mojangLookup.apply(uuid, null);
			if (lookup != null && lookup.name() != null && !lookup.name().isBlank()) {
				if (!UNRESOLVED_NAME.equals(lookup.name()) && !lookup.name().equals(uuid)) {
					return new PlayerNameResolution(lookup.name(), null);
				}
				failures.append(uuid).append(": no resolvable player name; ");
				continue;
			}

			String reason = lookup == null ? "empty lookup result" : lookup.failure();
			if (reason == null || reason.isBlank()) {
				reason = "unknown failure";
			}
			failures.append(uuid).append(": ").append(reason).append("; ");
		}

		return new PlayerNameResolution(null, failures.toString());
	}

	private static PlayerNameResolution resolvePlayerName(List<LinkedAccountManager.LinkEntry> entries) {
		return choosePlayerName(entries, KNOWN_PLAYER_NAMES::get, MojangUtils::lookupPlayerName);
	}

	/** Skip invalid empty output so a linked member keeps their current nickname. */
	static String renderNickname(String template, String playerName, String discordName) {
		if (template == null) {
			return null;
		}

		String rendered = template
				.replace(PLAYER_NAME_PLACEHOLDER, playerName == null ? "" : playerName)
				.replace(EFFECTIVE_NAME_PLACEHOLDER, playerName == null ? "" : playerName)
				.replace(DISCORD_NAME_PLACEHOLDER, discordName == null ? "" : discordName);
		rendered = sanitizeNickname(rendered);
		if (rendered.isEmpty()) {
			return null;
		}

		return truncateNickname(rendered);
	}

	static String sanitizeNickname(String value) {
		if (value == null) {
			return "";
		}

		StringBuilder sanitized = new StringBuilder(value.length());
		value.codePoints().forEach(codePoint -> sanitized.appendCodePoint(Character.isISOControl(codePoint) ? ' ' : codePoint));

		int start = 0;
		int end = sanitized.length();
		while (start < end && Character.isWhitespace(sanitized.charAt(start))) {
			start++;
		}
		while (end > start && Character.isWhitespace(sanitized.charAt(end - 1))) {
			end--;
		}
		return sanitized.substring(start, end);
	}

	/** Truncate at a code point boundary to preserve surrogate pairs. */
	static String truncateNickname(String value) {
		if (value == null) {
			return null;
		}
		if (value.codePointCount(0, value.length()) <= Member.MAX_NICKNAME_LENGTH) {
			return value;
		}
		return value.substring(0, value.offsetByCodePoints(0, Member.MAX_NICKNAME_LENGTH));
	}

	private static boolean needsMemberLoad(Guild guild) {
		int expectedCount = guild.getMemberCount();
		if (expectedCount <= 0) {
			return false;
		}
		int cached = guild.getMembers().size();
		return cached == 0 || cached < expectedCount / INCOMPLETE_MEMBER_FRACTION;
	}

	private static String template() {
		if (!isEnabled()) {
			return null;
		}

		String template = ConfigManager.getString("account_linking.nickname_sync.template", "");
		if (template == null || template.isBlank()) {
			warnOnce("template", "discord.nickname_sync.template_invalid");
			return null;
		}
		return template;
	}

	private static boolean isEnabled() {
		return ConfigManager.getBoolean("account_linking.nickname_sync.enable", false);
	}

	private static JDA availableJda() {
		JDA jda = DiscordManager.getJda();
		return (jda != null && jda.getStatus() == JDA.Status.CONNECTED) ? jda : null;
	}

	private static boolean isUntouchable(Member member) {
		return member.getUser().isBot();
	}

	private static boolean canManageNicknames(Guild guild) {
		if (!guild.getSelfMember().hasPermission(Permission.NICKNAME_MANAGE)) {
			warnOnce("missing_permission:" + guild.getId(), "discord.nickname_sync.missing_permission", guild.getName());
			return false;
		}
		return true;
	}

	private static void warnOnce(String key, String messageKey, Object... args) {
		if (WARNED.size() > MAX_TRACKED_ENTRIES) {
			WARNED.clear();
		}
		if (WARNED.add(key)) {
			LOGGER.warn(I18nManager.getDmccTranslation(messageKey, args));
		}
	}

	private static void submit(Runnable task) {
		if (!running) {
			return;
		}

		try {
			getOrCreateExecutor().execute(() -> {
				try {
					task.run();
				} catch (Exception e) {
					LOGGER.warn(I18nManager.getDmccTranslation("discord.nickname_sync.failed", e.toString()));
				}
			});
		} catch (RejectedExecutionException e) {
			LOGGER.warn(I18nManager.getDmccTranslation("discord.nickname_sync.failed", e.toString()));
		}
	}

	private static ScheduledExecutorService getOrCreateExecutor() {
		synchronized (NicknameSyncManager.class) {
			if (!running) {
				// Late JDA callbacks must not restart a stopped worker.
				throw new RejectedExecutionException("Nickname sync is not running");
			}
			if (executor == null || executor.isShutdown()) {
				executor = Executors.newSingleThreadScheduledExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-NicknameSync"));
			}
			return executor;
		}
	}

	/**
	 * The outcome of picking a player name for the nickname template; exactly one field is set.
	 */
	record PlayerNameResolution(String name, String failure) {
	}

	private enum SyncResult {
		UNCHANGED,
		UPDATED,
		SKIPPED
	}
}
