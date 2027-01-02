package com.xujiayao.discord_mc_chat.minecraft.events;

import com.xujiayao.discord_mc_chat.commands.impl.StatsCommand;
import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.Mode;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Info.ResponsePacket;
import com.xujiayao.discord_mc_chat.utils.EnvironmentUtils;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.UserNameToIdResolver;
import net.minecraft.stats.StatType;
import net.minecraft.util.TimeUtil;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Publishes game-thread snapshots and scans persisted play time on a separate schedule.
 *
 * @author Xujiayao
 */
final class MinecraftServerInfo implements StatsCommand.StatsProvider, AutoCloseable {
	private final MinecraftServer server;
	private final UserNameToIdResolver names;
	private final Path directory;
	private final String version = EnvironmentUtils.getMinecraftVersion();
	private final ScheduledExecutorService worker = Executors.newScheduledThreadPool(2, ExecutorServiceUtils.newThreadFactory("DMCC-ServerInfo"));
	private final AtomicBoolean sampling = new AtomicBoolean();
	private volatile Sample sample;
	private volatile int playersEverJoined;

	MinecraftServerInfo(MinecraftServer server) {
		this.server = server;
		this.names = server.services().nameToIdCache();
		this.directory = server.getWorldPath(LevelResource.PLAYER_STATS_DIR);
	}

	void start() {
		sample = capture();
		StatsCommand.setProvider(this);
		NetworkManager.registerInfoSupplier(this::response);
		worker.scheduleWithFixedDelay(this::refreshHistory, 0, 5, TimeUnit.MINUTES);
		worker.scheduleWithFixedDelay(this::refreshSample, 1, 1, TimeUnit.SECONDS);
	}

	@Override
	public void close() {
		worker.shutdownNow();
		NetworkManager.registerInfoSupplier(null);
		StatsCommand.setProvider(null);
	}

	private void refreshHistory() {
		try {
			if (Files.isDirectory(directory)) playersEverJoined = StatsCommand.countPlayersEverJoined(directory);
		} catch (InterruptedIOException e) {
			Thread.currentThread().interrupt();
		} catch (IOException | RuntimeException e) {
			LOGGER.warn(I18nManager.getDmccTranslation("commands.stats.read_failed", e.getMessage()));
		}
	}

	private void refreshSample() {
		// A stalled tick must not build up a queue of stale samples.
		if (!sampling.compareAndSet(false, true)) return;
		server.execute(() -> {
			try {
				if (!worker.isShutdown()) sample = capture();
			} catch (RuntimeException e) {
				LOGGER.warn(I18nManager.getDmccTranslation("commands.stats.read_failed", e.getMessage()));
			} finally {
				sampling.set(false);
			}
		});
	}

	private Sample capture() {
		var players = server.getPlayerList();
		Map<String, Integer> latency = new HashMap<>();
		for (var player : players.getPlayers()) {
			String display = player.getDisplayName().getString();
			addLatency(latency, display, player.connection.latency());
		}
		double mspt = (double) server.getAverageTickTimeNanos() / TimeUtil.NANOSECONDS_PER_MILLISECOND;
		var manager = server.tickRateManager();
		double tick = manager.isSprinting() ? 0 : manager.millisecondsPerTick();
		double tps = manager.isFrozen() ? 0 : 1000.0D / Math.max(tick, Math.max(1.0D, mspt));
		return new Sample(players.getPlayerCount(), players.getMaxPlayers(), Map.copyOf(latency), tps, mspt);
	}

	static void addLatency(Map<String, Integer> latency, String display, int millis) {
		// A chat mod may deliberately hide the account name.
		String key = display;
		for (int n = 2; latency.putIfAbsent(key, millis) != null; n++) key = display + " #" + n;
	}

	private ResponsePacket response() {
		String name = ModeManager.getMode() == Mode.SINGLE_SERVER ? "Internal" : ConfigManager.getString("multi_server.server_name");
		return sample.packet(name, version, playersEverJoined);
	}

	/** Values that require access to the running server. */
	record Sample(int online, int capacity, Map<String, Integer> latencies, double tps, double mspt) {
		ResponsePacket packet(String name, String version, int history) {
			// The network layer annotates individual responses with connection-specific metadata.
			Runtime runtime = Runtime.getRuntime();
			return new ResponsePacket(name, -1, version, online, capacity, latencies, history, tps, mspt,
					ManagementFactory.getRuntimeMXBean().getUptime() / 1000, runtime.totalMemory(), runtime.freeMemory());
		}
	}

	@Override
	public CompletableFuture<Map<UUID, Integer>> onlineValues(String type, String stat) {
		return server.submit(() -> {
			if (worker.isShutdown()) throw new IllegalStateException("Server stopped");
			var typeId = Identifier.tryParse(type);
			var statId = Identifier.tryParse(stat);
			if (typeId == null || statId == null) return Map.of();
			var category = BuiltInRegistries.STAT_TYPE.getValue(typeId);
			return category == null ? Map.of() : captureScores(category, statId);
		});
	}

	private <T> Map<UUID, Integer> captureScores(StatType<T> type, Identifier key) {
		if (!type.getRegistry().containsKey(key)) return Map.of();
		T value = type.getRegistry().getValue(key);
		Map<UUID, Integer> scores = new HashMap<>();
		for (var player : server.getPlayerList().getPlayers()) {
			scores.put(player.getUUID(), player.getStats().getValue(type, value));
		}
		return scores;
	}

	@Override public Path getStatsDirectory() { return directory; }

	@Override public String getPlayerName(UUID uuid) {
		return names.get(uuid).map(NameAndId::name).orElse(null);
	}

	@Override public List<String> getStatTypes() {
		return BuiltInRegistries.STAT_TYPE.keySet().stream().map(Identifier::toString).toList();
	}

	@Override public List<String> getStatNames(String type) {
		var key = Identifier.tryParse(StatsCommand.normalizeMinecraftNamespace(type));
		if (key == null) return List.of();
		return BuiltInRegistries.STAT_TYPE.get(key)
				.map(holder -> holder.value().getRegistry().keySet().stream().map(Identifier::toString).toList())
				.orElse(List.of());
	}
}
