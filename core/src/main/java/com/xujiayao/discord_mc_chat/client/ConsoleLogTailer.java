package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.logging.LogTailBuffer;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.ConsoleLogBatchPacket;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;

import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Forwards Minecraft console batches to the current DMCC server.
 *
 * @author Xujiayao
 */
final class ConsoleLogTailer {
	private static final Path LATEST_LOG_PATH = Path.of("logs", "latest.log");
	private static volatile ScheduledExecutorService executor;
	private static LogTailBuffer buffer;

	private ConsoleLogTailer() {
	}

	static synchronized void selectDestination(String identity) {
		buffer = LogTailBuffer.forDestination(buffer, identity);
	}

	static synchronized void updateEnabled(boolean enabled) {
		if (!enabled) {
			pause();
			if (buffer != null) buffer = buffer.withoutHistory();
		} else if (executor == null && buffer != null) {
			var worker = Executors.newSingleThreadScheduledExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-ConsoleLogTailer"));
			var source = buffer;
			executor = worker;
			worker.scheduleWithFixedDelay(() -> poll(worker, source), 0, 1, TimeUnit.SECONDS);
		}
	}

	static synchronized void pause() {
		if (executor != null) {
			executor.shutdown();
			executor = null;
		}
	}

	static synchronized void stop() {
		pause();
		buffer = null;
	}

	private static void poll(ScheduledExecutorService owner, LogTailBuffer source) {
		try {
			source.read(LATEST_LOG_PATH, false);
			ClientDMCC client = NetworkManager.getClient();
			// Pin this client so a reload cannot redirect a batch between lookup and write.
			while (executor == owner && client != null && client.isConnected()) {
				var batch = source.takeBatch();
				if (batch.isEmpty()) return;
				client.sendPacket(new ConsoleLogBatchPacket(batch));
			}
		} catch (Exception e) {
			if (executor == owner) LOGGER.warn(I18nManager.getDmccTranslation("client.console_log_tailer.poll_failed", e.getMessage()));
		}
	}
}
