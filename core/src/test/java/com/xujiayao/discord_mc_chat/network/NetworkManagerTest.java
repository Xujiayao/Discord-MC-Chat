package com.xujiayao.discord_mc_chat.network;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the hub connection registry and request lifetimes with in-memory channels.
 *
 * @author Xujiayao
 */
class NetworkManagerTest {
	private final EmbeddedChannel first = new EmbeddedChannel();
	private final EmbeddedChannel second = new EmbeddedChannel();

	@AfterEach void reset() {
		NetworkManager.clear();
		first.finishAndReleaseAll();
		second.finishAndReleaseAll();
	}

	@Test void simultaneousLoginsHaveOneWinner() throws Exception {
		var start = new CyclicBarrier(2);
		try (var executor = Executors.newFixedThreadPool(2)) {
			var attempts = executor.invokeAll(List.of(first, second).stream()
					.<java.util.concurrent.Callable<Boolean>>map(channel -> () -> {
						start.await(3, TimeUnit.SECONDS);
						return NetworkManager.addClientChannel(channel, "SMP");
					}).toList());
			assertNotEquals(attempts.getFirst().get(), attempts.getLast().get());
		}
		assertEquals(List.of("SMP"), NetworkManager.getConnectedClientNames());
		assertEquals(1, NetworkManager.chatDestinations("CMP").size());
	}

	@Test void staleDisconnectLeavesNewSessionIntact() {
		assertTrue(NetworkManager.addClientChannel(first, "SMP"));
		NetworkManager.clear();
		assertTrue(NetworkManager.addClientChannel(second, "SMP"));
		assertFalse(NetworkManager.removeClientChannel(first));
		assertTrue(NetworkManager.isClientConnected("SMP"));
		assertNotEquals(Long.MAX_VALUE, NetworkManager.getClientConnectionAgeSeconds("SMP"));
		assertEquals(List.of(second), NetworkManager.chatDestinations("CMP"));
	}
}
