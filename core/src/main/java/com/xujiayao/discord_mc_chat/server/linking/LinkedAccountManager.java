package com.xujiayao.discord_mc_chat.server.linking;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.utils.MojangUtils;
import tools.jackson.databind.JsonNode;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Coordinates persistent account links and OP synchronization.
 *
 * @author Xujiayao
 */
public final class LinkedAccountManager {
	private static final LinkFile STORE = new LinkFile(Path.of("./config/discord_mc_chat/account_linking/links.json"));
	private static volatile Function<String, String> discordNameResolver = Function.identity();

	private LinkedAccountManager() {
	}

	public static void setDiscordNameResolver(Function<String, String> resolver) {
		discordNameResolver = resolver;
	}

	public static String resolveDiscordName(String discordId) {
		return discordNameResolver.apply(discordId);
	}

	public static boolean load() {
		return STORE.load();
	}

	/** A failed flush keeps the current data in memory for a later retry. */
	public static boolean shutdown() {
		discordNameResolver = Function.identity();
		return STORE.shutdown();
	}

	/** Load the whole document before migrating legacy names, so a partial read cannot replace the original. */
	static ParsedLinks parseLinks(JsonNode root) {
		if (root == null || !root.isObject()) throw new IllegalArgumentException("Expected an account map in links.json");
		Map<String, List<LinkEntry>> links = new LinkedHashMap<>();
		var seen = new HashSet<UUID>();
		boolean migrated = false;
		for (var account : root.properties()) {
			if (account.getKey().isBlank() || !account.getValue().isArray()) {
				throw new IllegalArgumentException("Invalid account in links.json: " + account.getKey());
			}
			List<LinkEntry> entries = new ArrayList<>();
			for (JsonNode node : account.getValue()) {
				JsonNode time = node.path("linkedAt");
				if (!node.path("minecraftUuid").isString() || !time.isIntegralNumber() || !time.canConvertToLong()) {
					throw new IllegalArgumentException("Invalid link for account " + account.getKey());
				}
				String raw = node.path("minecraftUuid").asString();
				UUID uuid = UUID.fromString(raw);
				if (!uuid.toString().equalsIgnoreCase(raw) || !seen.add(uuid)) {
					throw new IllegalArgumentException("Malformed or duplicate Minecraft UUID: " + raw);
				}
				String name = readName(node, "playerName");
				String legacy = readName(node, "offlinePlayerName");
				migrated |= node.has("offlinePlayerName");
				entries.add(new LinkEntry(uuid.toString(), name == null ? legacy : name, time.asLong()));
			}
			if (!entries.isEmpty()) links.put(account.getKey(), List.copyOf(entries));
		}
		return new ParsedLinks(links, migrated);
	}

	private static String readName(JsonNode entry, String field) {
		JsonNode value = entry.path(field);
		if (value.isMissingNode() || value.isNull()) return null;
		if (!value.isString()) throw new IllegalArgumentException("Invalid " + field + " in links.json");
		return value.asString().isBlank() ? null : value.asString();
	}

	/** Validated links and the need for a one-time name migration. */
	record ParsedLinks(Map<String, List<LinkEntry>> links, boolean migrated) {
	}

	public static LinkResult linkAccount(String discordId, String discordName, String minecraftUuid, String minecraftName) {
		int limit = Math.max(0, ConfigManager.getInt("account_linking.max_minecraft_accounts_per_discord_user", 1));
		var result = STORE.link(discordId, new LinkEntry(minecraftUuid, minecraftName, System.currentTimeMillis()), limit);
		switch (result) {
			case SUCCESS -> {
				LOGGER.info(I18nManager.getDmccTranslation("linking.manager.linked", discordName, discordId, minecraftName, minecraftUuid));
				OpSyncManager.syncAll();
			}
			case UUID_ALREADY_LINKED -> {
				String owner = STORE.owner(minecraftUuid);
				if (owner != null) {
					LOGGER.warn(I18nManager.getDmccTranslation("linking.manager.uuid_already_linked", minecraftName, minecraftUuid, resolveDiscordName(owner), owner));
				}
			}
			case LIMIT_REACHED -> LOGGER.warn(I18nManager.getDmccTranslation("linking.manager.limit_reached", discordName, discordId, limit));
		}
		return result;
	}

	public static void updatePlayerName(String minecraftUuid, String playerName) {
		STORE.rename(minecraftUuid, playerName);
	}

	public static int unlinkByDiscordId(String discordId, String discordName) {
		int count = STORE.unlinkUser(discordId);
		if (count > 0) {
			LOGGER.info(I18nManager.getDmccTranslation("linking.manager.unlinked_discord", count, discordName, discordId));
			OpSyncManager.syncAll();
		}
		return count;
	}

	public static String unlinkByMinecraftUuid(String minecraftUuid, String minecraftName) {
		String discordId = STORE.unlinkPlayer(minecraftUuid);
		if (discordId != null) {
			LOGGER.info(I18nManager.getDmccTranslation("linking.manager.unlinked_minecraft", minecraftName, minecraftUuid, resolveDiscordName(discordId), discordId));
			OpSyncManager.syncAll();
		}
		return discordId;
	}

	public static String getDiscordIdByMinecraftUuid(String minecraftUuid) {
		return STORE.owner(minecraftUuid);
	}

	public static List<String> getMinecraftUuidsByDiscordId(String discordId) {
		return STORE.entries(discordId).stream().map(LinkEntry::minecraftUuid).toList();
	}

	public static boolean isMinecraftUuidLinked(String minecraftUuid) {
		return STORE.owner(minecraftUuid) != null;
	}

	public static List<LinkEntry> getLinkEntriesByDiscordId(String discordId) {
		return STORE.entries(discordId);
	}

	/** Immutable snapshot shared by the chat, nickname and OP workers until the next mutation. */
	public static Map<String, List<LinkEntry>> getAllLinks() {
		return STORE.snapshot();
	}

	public static String resolvePlayerName(LinkEntry entry) {
		if (entry.playerName() != null && !entry.playerName().isBlank()) return entry.playerName();
		return MojangUtils.resolvePlayerName(entry.minecraftUuid(), null);
	}

	/** Outcome of a binding request. */
	public enum LinkResult {
		SUCCESS, UUID_ALREADY_LINKED, LIMIT_REACHED
	}

	/** The last known name can be absent in older files. The creation time is in epoch milliseconds. */
	public record LinkEntry(String minecraftUuid, String playerName, long linkedAt) {
	}
}
