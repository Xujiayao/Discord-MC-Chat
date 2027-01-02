package com.xujiayao.discord_mc_chat.logging;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads a UTF-8 console log incrementally and buffers bounded batches for one destination.
 *
 * @author Xujiayao
 */
public final class LogTailBuffer {
	private static final int MAX_LINES_PER_BATCH = 80;
	private static final int MAX_CHARS_PER_BATCH = 6000;
	private static final int MAX_PENDING_LINES = 1000;

	private final String destination;
	private final ArrayDeque<String> lines = new ArrayDeque<>();
	private Object fileKey;
	private long offset;
	private boolean skipHistory;

	private LogTailBuffer(String destination, boolean skipHistory) {
		this.destination = destination;
		this.skipHistory = skipHistory;
	}

	/** First use includes startup history; a different destination starts at the current end. */
	public static LogTailBuffer forDestination(LogTailBuffer previous, String destination) {
		if (previous != null && previous.destination.equals(destination)) return previous;
		return new LogTailBuffer(destination, previous != null);
	}

	public LogTailBuffer withoutHistory() {
		return new LogTailBuffer(destination, true);
	}

	public synchronized void read(Path path, boolean clearOnRotation) throws IOException {
		BasicFileAttributes attributes;
		try {
			attributes = Files.readAttributes(path, BasicFileAttributes.class);
		} catch (NoSuchFileException missing) {
			// The next file may already be larger than the old offset when rotation finishes.
			fileKey = null;
			offset = 0;
			skipHistory = false;
			return;
		}
		boolean replaced = fileKey != null && attributes.fileKey() != null && !fileKey.equals(attributes.fileKey());
		if (replaced || attributes.size() < offset) {
			offset = 0;
			if (clearOnRotation) lines.clear();
		}
		fileKey = attributes.fileKey();
		if (skipHistory) {
			offset = attributes.size();
			skipHistory = false;
		}
		if (attributes.size() == offset) return;

		try (FileChannel file = FileChannel.open(path);
		     var reader = new BufferedReader(new InputStreamReader(Channels.newInputStream(file), StandardCharsets.UTF_8))) {
			file.position(offset);
			String line;
			while ((line = reader.readLine()) != null) {
				if (line.isBlank()) continue;
				if (line.length() > MAX_CHARS_PER_BATCH) {
					int end = Character.isHighSurrogate(line.charAt(MAX_CHARS_PER_BATCH - 1))
							? MAX_CHARS_PER_BATCH - 1 : MAX_CHARS_PER_BATCH;
					line = line.substring(0, end);
				}
				if (lines.size() == MAX_PENDING_LINES) lines.removeFirst();
				lines.addLast(line);
			}
			offset = file.position();
		}
	}

	public synchronized List<String> takeBatch() {
		if (lines.isEmpty()) return List.of();
		List<String> batch = new ArrayList<>();
		int chars = 0;
		while (!lines.isEmpty() && batch.size() < MAX_LINES_PER_BATCH) {
			chars += lines.getFirst().length() + 1;
			if (!batch.isEmpty() && chars > MAX_CHARS_PER_BATCH) break;
			batch.add(lines.removeFirst());
		}
		return List.copyOf(batch);
	}

	public synchronized void clearPending() {
		lines.clear();
	}
}
