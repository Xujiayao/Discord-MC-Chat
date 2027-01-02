package com.xujiayao.discord_mc_chat.utils;

import com.xujiayao.discord_mc_chat.config.I18nManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Lists and reads log files under the configured size limit.
 *
 * @author Xujiayao
 */
public final class LogFileUtils {

	private static final String LOGS_DIR = "./logs";
	// Replies buffer the entire attachment. The cap applies after decompression.
	private static final int MAX_LOG_FILE_BYTES = 8 * 1024 * 1024;

	private LogFileUtils() {
	}

	/** Lists .log and .log.gz files in descending filename order. */
	public static List<String> listLogFiles() {
		Path dir = Paths.get(LOGS_DIR);

		if (!Files.exists(dir) || !Files.isDirectory(dir)) {
			return List.of();
		}

		try (Stream<Path> stream = Files.list(dir)) {
			return stream.filter(Files::isRegularFile)
					.filter(p -> {
						String name = p.getFileName().toString();
						return name.endsWith(".log") || name.endsWith(".log.gz");
					})
					.sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
					.map(p -> p.getFileName().toString())
					.toList();
		} catch (IOException e) {
			LOGGER.error(I18nManager.getDmccTranslation("commands.log.list_failed"), e);
			return List.of();
		}
	}

	/** Returns the decoded log bytes or null if the file is unavailable, rejected or too large. */
	public static byte[] readLogFile(String fileName) {
		Path logsDir = Paths.get(LOGS_DIR).toAbsolutePath().normalize();
		Path filePath = logsDir.resolve(fileName).normalize();

		// Restrict user-supplied paths to the log directory.
		if (!filePath.startsWith(logsDir)) {
			LOGGER.error(I18nManager.getDmccTranslation("commands.log.read_failed", fileName));
			return null;
		}

		if (!Files.exists(filePath) || !Files.isRegularFile(filePath)) {
			return null;
		}

		try {
			if (fileName.endsWith(".gz")) {
				try (InputStream fis = Files.newInputStream(filePath);
				     GZIPInputStream gzis = new GZIPInputStream(fis)) {
					return readBounded(gzis, fileName);
				}
			} else {
				if (Files.size(filePath) > MAX_LOG_FILE_BYTES) {
					LOGGER.error(I18nManager.getDmccTranslation("commands.log.read_failed", fileName));
					return null;
				}
				return Files.readAllBytes(filePath);
			}
		} catch (IOException e) {
			LOGGER.error(I18nManager.getDmccTranslation("commands.log.read_failed", fileName), e);
			return null;
		}
	}

	private static byte[] readBounded(InputStream in, String fileName) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buffer = new byte[8192];
		int read;
		while ((read = in.read(buffer)) != -1) {
			if (out.size() + read > MAX_LOG_FILE_BYTES) {
				LOGGER.error(I18nManager.getDmccTranslation("commands.log.read_failed", fileName));
				return null;
			}
			out.write(buffer, 0, read);
		}
		return out.toByteArray();
	}
}
