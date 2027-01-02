package com.xujiayao.discord_mc_chat.server.linking;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.xujiayao.discord_mc_chat.Constants.JSON_MAPPER;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises invalid and legacy binding files before any rewrite is scheduled.
 *
 * @author Xujiayao
 */
class LinkFormatTest {
	private static final String UUID_A = UUID.randomUUID().toString();
	private static final String ENTRY = "{\"minecraftUuid\":\"" + UUID_A + "\",\"linkedAt\":17}";

	@Test
	void rejectsPartiallyCorruptRecordsAndDuplicateOwners() {
		for (String json : List.of("null", "[]", "{\"42\":{}}", "{\"42\":[{}]}",
				"{\"42\":[" + ENTRY + ",null]}", "{\"42\":[" + ENTRY + "],\"43\":[" + ENTRY + "]}",
				"{\"42\":[" + ENTRY.replace(UUID_A, "broken") + "]}",
				"{\"42\":[" + ENTRY.replace("17}", "\"bad\"}") + "]}")) {
			assertThrows(IllegalArgumentException.class, () -> LinkedAccountManager.parseLinks(JSON_MAPPER.readTree(json)), json);
		}
	}

	@Test
	void acceptsNullAndLegacyNamesAndPrefersCurrentName() {
		String record = ENTRY.replace("17}", "17,\"offlinePlayerName\":\"Old\",\"playerName\":\"New\"}");
		for (String name : List.of("New", "Old", "")) {
			var parsed = LinkedAccountManager.parseLinks(JSON_MAPPER.readTree("{\"42\":[" + record + "]}"));
			assertTrue(parsed.migrated());
			var entry = parsed.links().get("42").getFirst();
			assertEquals(name.isEmpty() ? null : name, entry.playerName());
			assertEquals(17L, entry.linkedAt());
			record = record.replace("\"" + name + "\"", "null");
		}
	}

	@Test
	void invalidDocumentsStayIntact(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("links.json");
		var links = new LinkFile(file);
		for (String corrupt : List.of("", "{", "[]", "{} {}", "{\"42\":[],\"42\":[]}", "{\"42\":[" + ENTRY + ",{}]}")) {
			Files.writeString(file, corrupt);
			assertFalse(links.load(), corrupt);
			assertTrue(links.shutdown());
			assertEquals(corrupt, Files.readString(file));
		}
	}

	@Test
	void failedFlushRetainsLinksAndRetriesBeforeReload(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("links.json");
		Path previous = dir.resolve("before.json");
		var links = new LinkFile(file);
		assertTrue(links.load());
		Files.move(file, previous);
		Files.createDirectory(file);
		Files.writeString(file.resolve("block"), "keep");
		assertEquals(LinkedAccountManager.LinkResult.SUCCESS, links.link("42", new LinkedAccountManager.LinkEntry(UUID_A, "Test", 17), 1));
		assertFalse(links.shutdown());
		assertEquals("42", links.owner(UUID_A));
		assertFalse(links.load());
		Files.move(file, dir.resolve("blocked"));
		Files.move(previous, file);
		assertTrue(links.load());
		assertEquals("42", links.owner(UUID_A));
		assertEquals("Test", links.entries("42").getFirst().playerName());
		Files.writeString(file, "{}");
		assertTrue(links.load());
		assertNull(links.owner(UUID_A));
		assertTrue(links.shutdown());
		try (var files = Files.list(dir)) {
			assertFalse(files.anyMatch(f -> f.toString().endsWith(".tmp")));
		}
	}

	@Test
	void snapshotsStayStableAcrossConcurrentChanges(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("links.json");
		var links = new LinkFile(file);
		assertTrue(links.load());
		var first = new LinkedAccountManager.LinkEntry(UUID_A, "First", 13);
		assertEquals(LinkedAccountManager.LinkResult.SUCCESS, links.link("42", first, 1));
		assertEquals(LinkedAccountManager.LinkResult.UUID_ALREADY_LINKED, links.link("21", first, 0));
		var second = new LinkedAccountManager.LinkEntry(UUID.randomUUID().toString(), "Other", 15);
		assertEquals(LinkedAccountManager.LinkResult.LIMIT_REACHED, links.link("42", second, 1));
		var before = links.snapshot();
		assertThrows(UnsupportedOperationException.class, () -> before.get("42").clear());
		assertThrows(UnsupportedOperationException.class, before::clear);
		try (var workers = Executors.newFixedThreadPool(2)) {
			var updates = workers.submit(() -> {
				for (int i = 0; i < 250; i++) {
					links.rename(UUID_A, "Name" + i);
					assertEquals(LinkedAccountManager.LinkResult.SUCCESS, links.link("42", second, 0));
					assertEquals("42", links.unlinkPlayer(second.minecraftUuid()));
				}
			});
			var reads = workers.submit(() -> {
				for (int i = 0; i < 1000; i++) {
					var batch = links.snapshot().get("42");
					assertEquals(13, batch.getFirst().linkedAt());
					assertEquals(UUID_A, batch.getFirst().minecraftUuid());
				}
			});
			reads.get(10, TimeUnit.SECONDS);
			updates.get(10, TimeUnit.SECONDS);
		}
		assertEquals(List.of(first), before.get("42"));
		assertTrue(links.shutdown());
		assertTrue(links.load());
		assertEquals("Name249", links.entries("42").getFirst().playerName());
		assertEquals(1, links.unlinkUser("42"));
		assertTrue(links.shutdown());
		assertTrue(JSON_MAPPER.readTree(file.toFile()).isEmpty());
	}
}
