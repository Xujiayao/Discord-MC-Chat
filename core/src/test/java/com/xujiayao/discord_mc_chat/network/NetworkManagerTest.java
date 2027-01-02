package com.xujiayao.discord_mc_chat.network;

import com.xujiayao.discord_mc_chat.BuildInfo;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Console;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Execute;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Info;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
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
					.<Callable<Boolean>>map(channel -> () -> {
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

	@Test void overlappingQueriesMatchTheirOwnConnectionAndRequest() throws Exception {
		NetworkManager.addClientChannel(first, "SMP");
		NetworkManager.addClientChannel(second, "CMP");
		var a = NetworkManager.requestAutoComplete("foo", true, Map.of("SMP", 0), 10);
		var b = NetworkManager.requestAutoComplete("bar", true, Map.of("SMP", 3), 10);
		Console.AutoCompleteRequestPacket foo = first.readOutbound();
		Console.AutoCompleteRequestPacket bar = first.readOutbound();
		assertNotEquals(foo.requestId, bar.requestId);
		assertEquals(0, foo.opLevel);
		assertEquals(3, bar.opLevel);
		assertEquals("bar", bar.input);
		assertNull(second.readOutbound());
		NetworkManager.cacheConsoleAutoCompleteResponse(second, new Console.AutoCompleteResponsePacket(foo.requestId, List.of("wrong server")));
		NetworkManager.cacheExecuteAutoCompleteResponse(first, new Execute.AutoCompleteResponsePacket(foo.requestId, List.of("wrong kind")));
		NetworkManager.cacheConsoleAutoCompleteResponse(first, new Console.AutoCompleteResponsePacket(bar.requestId, List.of("bar")));
		NetworkManager.cacheConsoleAutoCompleteResponse(first, new Console.AutoCompleteResponsePacket(bar.requestId, List.of("duplicate")));
		assertFalse(a.isDone());
		assertEquals(Map.of("SMP", List.of("bar")), b.get(1, TimeUnit.SECONDS));
		NetworkManager.cacheConsoleAutoCompleteResponse(first, new Console.AutoCompleteResponsePacket(foo.requestId, List.of("foo")));
		assertEquals(Map.of("SMP", List.of("foo")), a.get(1, TimeUnit.SECONDS));
	}

	@Test void eachServerGetsItsOwnPermissionsAndDisconnectReturnsTheOthers() throws Exception {
		NetworkManager.addClientChannel(first, "SMP");
		NetworkManager.addClientChannel(second, "CMP");
		var all = NetworkManager.requestAutoComplete("log", false, Map.of("SMP", -1, "CMP", 4), 10);
		Execute.AutoCompleteRequestPacket a = first.readOutbound();
		Execute.AutoCompleteRequestPacket b = second.readOutbound();
		assertEquals(-1, a.opLevel);
		assertEquals(4, b.opLevel);
		NetworkManager.cacheExecuteAutoCompleteResponse(second, new Execute.AutoCompleteResponsePacket(b.requestId, List.of("log")));
		assertFalse(all.isDone());
		NetworkManager.removeClientChannel(first);
		assertEquals(Map.of("CMP", List.of("log")), all.get(1, TimeUnit.SECONDS));
	}

	@Test void timeoutClearAndReconnectRejectLateReplies() throws Exception {
		NetworkManager.addClientChannel(first, "SMP");
		var levels = Map.of("SMP", 4);
		var expired = NetworkManager.requestAutoComplete("log", false, levels, 0);
		Execute.AutoCompleteRequestPacket a = first.readOutbound();
		assertTrue(expired.get(1, TimeUnit.SECONDS).isEmpty());
		var old = NetworkManager.requestAutoComplete("stats", false, levels, 10);
		NetworkManager.cacheExecuteAutoCompleteResponse(first, new Execute.AutoCompleteResponsePacket(a.requestId, List.of("log")));
		assertFalse(old.isDone());
		NetworkManager.clear();
		assertTrue(old.get(1, TimeUnit.SECONDS).isEmpty());
		NetworkManager.addClientChannel(second, "SMP");
		var current = NetworkManager.requestAutoComplete("info", false, levels, 10);
		Execute.AutoCompleteRequestPacket c = second.readOutbound();
		NetworkManager.cacheExecuteAutoCompleteResponse(first, new Execute.AutoCompleteResponsePacket(c.requestId, List.of("late")));
		assertFalse(current.isDone());
		NetworkManager.cacheExecuteAutoCompleteResponse(second, new Execute.AutoCompleteResponsePacket(c.requestId, List.of("info")));
		assertEquals(Map.of("SMP", List.of("info")), current.get(1, TimeUnit.SECONDS));
	}

	@Test void failedWriteCompletesWithoutTheTimeout() throws Exception {
		first.pipeline().addLast(new ChannelOutboundHandlerAdapter() {
			@Override public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
				promise.setFailure(new IllegalStateException("write failed"));
			}
		});
		NetworkManager.addClientChannel(first, "Internal");
		var failed = NetworkManager.requestAutoComplete("time", true, Map.of("Internal", 0), 10);
		assertTrue(failed.get(1, TimeUnit.SECONDS).isEmpty());
	}

	@Test void concurrentInfoUsesHubNamesAndHubTime() throws Exception {
		var sent = new java.util.concurrent.LinkedBlockingQueue<Info.RequestPacket>();
		first.pipeline().addLast(new ChannelOutboundHandlerAdapter() {
			@Override public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
				sent.add((Info.RequestPacket) message);
				promise.setSuccess();
			}
		});
		NetworkManager.addClientChannel(first, "SMP");
		var a = CompletableFuture.supplyAsync(() -> NetworkManager.requestClientInfo(10));
		var queryA = sent.poll(3, TimeUnit.SECONDS);
		assertNotNull(queryA);
		var b = CompletableFuture.supplyAsync(() -> NetworkManager.requestClientInfo(10));
		var queryB = sent.poll(3, TimeUnit.SECONDS);
		assertNotNull(queryB);
		var sample = new Info.ResponsePacket("local", 1234, "26.4.1", 2, 20, Map.of(), 3, 20, 10, 1, 1, 0);
		var reply = new Info.ResponsePacket(queryB.requestId, "spoof", Long.MAX_VALUE, sample);
		NetworkManager.cacheInfoResponse(first, BuildInfo.UNKNOWN, reply);
		var result = b.get(1, TimeUnit.SECONDS).get("SMP").packet();
		assertEquals("SMP", result.serverName);
		assertTrue(result.connectionLatencyMillis >= 0 && result.connectionLatencyMillis < 10_000);
		assertEquals(Long.MAX_VALUE, reply.connectionLatencyMillis);
		assertEquals("local", sample.serverName);
		assertEquals(1234, sample.connectionLatencyMillis);
		assertFalse(a.isDone());
		NetworkManager.cacheInfoResponse(first, BuildInfo.UNKNOWN, new Info.ResponsePacket(queryA.requestId, "x", 0, sample));
		assertEquals(queryA.requestId, a.get(1, TimeUnit.SECONDS).get("SMP").packet().requestId);
	}
}
