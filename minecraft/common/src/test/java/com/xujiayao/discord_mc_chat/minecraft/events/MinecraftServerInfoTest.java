package com.xujiayao.discord_mc_chat.minecraft.events;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks snapshot isolation and name collisions.
 *
 * @author Xujiayao
 */
class MinecraftServerInfoTest {
	@Test void simultaneousReadersCanAnnotateTheirOwnPacket() {
		var sample = new MinecraftServerInfo.Sample(2, 20, Map.of("A", 5, "B", 10), 20, 15);
		var first = sample.packet("SMP", "26.4.1", 11);
		var measured = new com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Info.ResponsePacket(5, "SMP", 120, first);
		assertEquals(120, measured.connectionLatencyMillis);
		assertEquals(-1, first.connectionLatencyMillis);
		var second = sample.packet("CMP", "26.4.1", 12);
		assertEquals(-1, second.connectionLatencyMillis);
		assertEquals(12, second.playersEverJoined);
		assertEquals("SMP", first.serverName);
	}

	@Test void duplicateOrBlankNamesDoNotHidePlayers() {
		Map<String, Integer> latencies = new HashMap<>();
		MinecraftServerInfo.addLatency(latencies, "", 1);
		MinecraftServerInfo.addLatency(latencies, " #2", 2);
		MinecraftServerInfo.addLatency(latencies, "", 3);
		assertEquals(Map.of("", 1, " #2", 2, " #3", 3), latencies);
	}
}
