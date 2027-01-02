package com.xujiayao.discord_mc_chat.logging;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies console destination changes and batch limits against local log files.
 *
 * @author Xujiayao
 */
class LogTailBufferTest {
	@TempDir Path dir;

	@Test void onlySameDestinationCanReplay() throws IOException {
		var path = Files.writeString(dir.resolve("test.log"), "旧消息\r\n\n");
		var a = LogTailBuffer.forDestination(null, "A");
		a.read(path, false);
		var same = LogTailBuffer.forDestination(a, "A");
		same.read(path, false);
		assertEquals(List.of("旧消息"), same.takeBatch());
		Files.writeString(path, "pending\n", StandardOpenOption.APPEND);
		a.read(path, false);
		var b = LogTailBuffer.forDestination(a, "B");
		b.read(path, false);
		assertTrue(b.takeBatch().isEmpty());
		Files.writeString(path, "新消息\n", StandardOpenOption.APPEND);
		b.read(path, false);
		assertEquals(List.of("新消息"), b.takeBatch());
		var enabledAgain = b.withoutHistory();
		enabledAgain.read(path, false);
		assertTrue(enabledAgain.takeBatch().isEmpty());
	}

	@Test void missingFileDuringDestinationChangeDoesNotRestoreHistory() throws IOException {
		var old = LogTailBuffer.forDestination(null, "original");
		var path = dir.resolve("delayed.log");
		var next = LogTailBuffer.forDestination(old, "new");
		next.read(path, true);
		Files.writeString(path, "previous destination\n");
		next.read(path, true);
		assertTrue(next.takeBatch().isEmpty());
		Files.writeString(path, "current\n", StandardOpenOption.APPEND);
		next.read(path, true);
		assertEquals(List.of("current"), next.takeBatch());
	}

	@Test void boundedBatchesAndSafeUnicodeTruncation() throws IOException {
		var path = Files.writeString(dir.resolve("test.log"), "discard\n" + "x\n".repeat(1000));
		var tail = LogTailBuffer.forDestination(null, "a");
		tail.read(path, true);
		var batch = tail.takeBatch();
		assertEquals(80, batch.size());
		assertEquals("x", batch.getFirst());
		int n = batch.size();
		while (!(batch = tail.takeBatch()).isEmpty()) n += batch.size();
		assertEquals(1000, n);
		String head = "a".repeat(5999);
		Files.writeString(path, head + "😀\na\n", StandardOpenOption.APPEND);
		tail.read(path, true);
		assertEquals(List.of(head), tail.takeBatch());
		assertEquals(List.of("a"), tail.takeBatch());
	}

	@Test void rotationAndTruncationRespectPendingPolicy() throws IOException {
		for (boolean clear : List.of(true, false)) {
			var path = Files.writeString(dir.resolve("rotate.log"), "before\n");
			var tail = LogTailBuffer.forDestination(null, "a");
			tail.read(path, clear);
			Files.writeString(path, "now\n");
			tail.read(path, clear);
			assertEquals(clear ? List.of("now") : List.of("before", "now"), tail.takeBatch());
			Files.delete(path);
			tail.read(path, clear);
			Files.writeString(path, "replacement\n");
			tail.read(path, clear);
			assertEquals(List.of("replacement"), tail.takeBatch());
		}
	}
}
