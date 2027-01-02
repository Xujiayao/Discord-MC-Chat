package com.xujiayao.discord_mc_chat.commands.impl;

import com.xujiayao.discord_mc_chat.commands.Command;
import com.xujiayao.discord_mc_chat.commands.CommandSender;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.utils.JsonUtils;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.ObjIntConsumer;

/**
 * Combines saved statistics with the current values of online players.
 *
 * @author Xujiayao
 */
public final class StatsCommand implements Command {

	private static volatile StatsProvider provider;

	public static StatsProvider getProvider() {
		return provider;
	}

	public static void setProvider(StatsProvider provider) {
		StatsCommand.provider = provider;
	}

	public static String normalizeMinecraftNamespace(String value) {
		if (value == null || value.isBlank() || value.contains(":")) {
			return value;
		}

		return "minecraft:" + value;
	}

	/** Count persisted play-time records on the background scanner. */
	public static int countPlayersEverJoined(Path directory) throws IOException {
		return scan(directory, "minecraft:custom", "minecraft:play_time", (_, _) -> {});
	}

	@Override
	public String name() {
		return "stats";
	}

	@Override
	public CommandArgument[] args() {
		return new CommandArgument[]{
				new CommandArgument("type", I18nManager.getDmccTranslation("commands.stats.args_desc.type")),
				new CommandArgument("stat", I18nManager.getDmccTranslation("commands.stats.args_desc.stat"))
		};
	}

	@Override
	public String description() {
		return I18nManager.getDmccTranslation("commands.stats.description");
	}

	@Override
	public void execute(CommandSender sender, String... args) {
		StatsProvider source = provider;
		if (source == null) {
			sender.reply(I18nManager.getDmccTranslation("commands.stats.server_not_ready"));
			return;
		}

		String type = normalizeMinecraftNamespace(args[0]);
		String stat = normalizeMinecraftNamespace(args[1]);
		Path statsDir = source.getStatsDirectory();
		List<Score> leaderboard = new ArrayList<>();

		try {
			// CommandManager invokes this on its worker. Only the online snapshot needs a tick.
			var online = source.onlineValues(type, stat).get(1, TimeUnit.SECONDS);
			if (!Files.isDirectory(statsDir) && online.isEmpty()) {
				sender.reply(I18nManager.getDmccTranslation("commands.stats.dir_not_found"));
				return;
			}
			values(statsDir, type, stat, online).forEach((uuid, value) -> {
				String name = source.getPlayerName(uuid);
				leaderboard.add(new Score(name == null || name.isBlank() ? uuid.toString() : name, value));
			});
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return;
		} catch (Exception e) {
			sender.reply(I18nManager.getDmccTranslation("commands.stats.read_failed", e.getMessage()));
			return;
		}

		if (leaderboard.isEmpty()) {
			sender.reply(I18nManager.getDmccTranslation("commands.stats.no_stats", type, stat));
			return;
		}

		leaderboard.sort((a, b) -> Integer.compare(b.value(), a.value()));
		int maxWidth = Math.max(4, String.valueOf(leaderboard.getFirst().value()).length());

		String format = "%-" + maxWidth + "d %s";

		StringBuilder sb = new StringBuilder();
		String colon = I18nManager.getDmccTranslation("commands.stats.colon");

		sb.append("========== ").append(I18nManager.getDmccTranslation("commands.stats.stats")).append(" ==========\n\n")
				.append(I18nManager.getDmccTranslation("commands.stats.args_desc.type")).append(colon).append(type).append("\n")
				.append(I18nManager.getDmccTranslation("commands.stats.args_desc.stat")).append(colon).append(stat).append("\n\n");

		for (int i = 0; i < leaderboard.size(); i++) {
			Score entry = leaderboard.get(i);
			sb.append(String.format(format, entry.value(), entry.name()));
			if (i < leaderboard.size() - 1) {
				sb.append("\n");
			}
		}

		sender.reply(sb.toString());
	}

	static Map<UUID, Integer> values(Path directory, String type, String stat, Map<UUID, Integer> online) throws IOException {
		Map<UUID, Integer> scores = new HashMap<>();
		if (Files.isDirectory(directory)) scan(directory, type, stat, scores::put);
		online.forEach((id, score) -> {
			if (score > 0) scores.put(id, score);
			else scores.remove(id);
		});
		return scores;
	}

	private static int scan(Path directory, String type, String stat, ObjIntConsumer<UUID> accept) throws IOException {
		int count = 0;
		try (var files = Files.newDirectoryStream(directory, "*.json")) {
			for (Path file : files) {
				if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
				if (!Files.isRegularFile(file)) continue;
				String name = file.getFileName().toString();
				UUID id;
				try {
					id = UUID.fromString(name.substring(0, name.length() - 5));
				} catch (IllegalArgumentException ignored) {
					continue;
				}
				int value = JsonUtils.getStat(file, type, stat);
				if (value <= 0) continue;
				accept.accept(id, value);
				count++;
			}
		}
		return count;
	}

	/** A leaderboard row. Different UUIDs may have the same name. */
	private record Score(String name, int value) {}

	/** Provides registry metadata and live values from the current game server. */
	public interface StatsProvider {
		/** Include zeroes to override old values on disk after a reset. */
		CompletableFuture<Map<UUID, Integer>> onlineValues(String type, String stat);

		Path getStatsDirectory();

		/** Returns null on a cache miss. */
		String getPlayerName(UUID uuid);

		List<String> getStatTypes();

		List<String> getStatNames(String type);
	}
}
