package com.xujiayao.discord_mc_chat.standalone;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.Mode;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.logging.LogTailBuffer;
import com.xujiayao.discord_mc_chat.logging.impl.LoggerImpl;
import com.xujiayao.discord_mc_chat.server.discord.DiscordManager;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;

import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Mirrors the standalone process log and reports forwarding status to its Discord console.
 *
 * @author Xujiayao
 */
public final class StandaloneConsoleForwarder {
	private static volatile ScheduledExecutorService executor;
	private static LogTailBuffer buffer;

	private StandaloneConsoleForwarder() {
	}

	public static synchronized void start() {
		if (executor != null || ModeManager.getMode() != Mode.STANDALONE) return;
		String channel = ConfigManager.getString("console_forwarding.channel_for_standalone", "").trim();
		if (!ConfigManager.getBoolean("console_forwarding.enable", false) || channel.isBlank()) {
			buffer = LogTailBuffer.forDestination(buffer, channel).withoutHistory();
			return;
		}
		if (!DiscordManager.sendStandaloneConsoleStatusMessage(true)) {
			LOGGER.warn(I18nManager.getDmccTranslation("standalone_console.disabled", channel));
			return;
		}

		buffer = LogTailBuffer.forDestination(buffer, channel);
		var source = buffer;
		var worker = Executors.newSingleThreadScheduledExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-StandaloneConsole"));
		executor = worker;
		worker.scheduleWithFixedDelay(() -> poll(worker, source, channel), 0, 1, TimeUnit.SECONDS);
	}

	public static synchronized void shutdown() {
		var worker = executor;
		if (worker == null) return;
		executor = null;
		worker.shutdown();
		try {
			if (!worker.awaitTermination(2, TimeUnit.SECONDS)) worker.shutdownNow();
		} catch (InterruptedException e) {
			worker.shutdownNow();
			Thread.currentThread().interrupt();
		}
		buffer.clearPending();
		DiscordManager.sendStandaloneConsoleStatusMessage(false);
	}

	private static void poll(ScheduledExecutorService owner, LogTailBuffer source, String channel) {
		try {
			Path path = LoggerImpl.getCurrentLogFilePath();
			if (path == null) return;
			source.read(path, true);
			while (executor == owner) {
				if (DiscordManager.hasStandaloneConsoleSendFailed()) {
					LOGGER.warn(I18nManager.getDmccTranslation("standalone_console.send_failed"));
					break;
				}
				var batch = source.takeBatch();
				if (batch.isEmpty()) return;
				if (!DiscordManager.sendStandaloneConsoleBatch(batch)) {
					LOGGER.warn(I18nManager.getDmccTranslation("standalone_console.disabled", channel));
					break;
				}
			}
			if (executor == owner) {
				source.clearPending();
				owner.shutdown();
			}
		} catch (Exception e) {
			if (executor == owner) LOGGER.error(I18nManager.getDmccTranslation("standalone_console.failed", e.getMessage()), e);
		}
	}
}
