package com.xujiayao.discord_mc_chat.commands.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks disk and live statistics without a Minecraft server.
 *
 * @author Xujiayao
 */
class StatsCommandTest {
	@TempDir Path directory;

	@Test void skipsInvalidAndZeroFiles() throws IOException {
		stat(42);
		stat(0);
		Files.writeString(directory.resolve(UUID.randomUUID() + ".json"), "{");
		Files.writeString(directory.resolve("not-a-player.json"), "{}");
		assertEquals(1, StatsCommand.countPlayersEverJoined(directory));
	}

	@Test void onlineValuesReplaceDiskIncludingResets() throws IOException {
		var current = stat(9);
		var reset = stat(17);
		var offline = stat(4);
		var fresh = UUID.randomUUID();
		var actual = StatsCommand.values(directory, "minecraft:custom", "minecraft:play_time",
				Map.of(current, 11, reset, 0, fresh, 2));
		assertEquals(Map.of(current, 11, offline, 4, fresh, 2), actual);
	}

	private UUID stat(int value) throws IOException {
		UUID id = UUID.randomUUID();
		Files.writeString(directory.resolve(id + ".json"),
				"{\"stats\":{\"minecraft:custom\":{\"minecraft:play_time\":" + value + "}}}");
		return id;
	}
}
