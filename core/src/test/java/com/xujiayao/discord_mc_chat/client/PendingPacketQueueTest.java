package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.PublicPlayerChat;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.SourceMentionNotice;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.ConsoleLogBatchPacket;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.MinecraftEventPacket;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class PendingPacketQueueTest {
	private final List<EmbeddedChannel> channels = new ArrayList<>();
	private long owner = PendingPacketQueue.onClientIdentity("primary");

	private EmbeddedChannel connect(ChannelHandler... handlers) {
		EmbeddedChannel ch = new EmbeddedChannel(handlers);
		ch.freezeTime();
		channels.add(ch);
		assertTrue(PendingPacketQueue.onConnecting(ch, owner));
		return ch;
	}

	private EmbeddedChannel ready(ChannelHandler... handlers) {
		EmbeddedChannel ch = connect(handlers);
		assertTrue(PendingPacketQueue.onAuthenticated(ch, "global"));
		return ch;
	}

	private static PublicPlayerChat chat(int sequence) {
		return new PublicPlayerChat(new UUID(0, sequence), "global", new UUID(1, 1), "Alice", "Alice", "", "same text");
	}

	private static void expect(EmbeddedChannel ch, int sequence, boolean replay) {
		PublicPlayerChat actual = assertInstanceOf(PublicPlayerChat.class, ch.readOutbound());
		assertEquals(new UUID(0, sequence), actual.id);
		assertEquals("global", actual.route);
		assertEquals(replay, actual.replay);
	}

	private static void advance(EmbeddedChannel ch, int millis) {
		ch.advanceTimeBy(millis, TimeUnit.MILLISECONDS);
		ch.runScheduledPendingTasks();
		ch.runPendingTasks();
	}

	@AfterEach
	void cleanup() {
		PendingPacketQueue.discard(owner);
		channels.forEach(EmbeddedChannel::finishAndReleaseAll);
	}

	@Test
	void firstHandshakeCannotAdoptChatOrNotifications() {
		EmbeddedChannel ch = connect();
		assertFalse(PendingPacketQueue.isReady(ch));
		assertFalse(PendingPacketQueue.onAuthenticated(ch, ""));
		assertFalse(PendingPacketQueue.enqueue(chat(1)));
		assertFalse(PendingPacketQueue.enqueue(new SourceMentionNotice(chat(1).id, "ping", "title", Set.of(), true)));
		var join = new MinecraftEventPacket(MinecraftEventPacket.MessageType.PLAYER_JOIN, Map.of());
		var console = new ConsoleLogBatchPacket(List.of("test"));
		assertTrue(PendingPacketQueue.enqueue(join));
		assertTrue(PendingPacketQueue.enqueue(console));
		ch.runPendingTasks();
		assertNull(ch.readOutbound());
		assertTrue(PendingPacketQueue.onAuthenticated(ch, "global"));
		ch.runPendingTasks();
		assertSame(join, ch.readOutbound());
		assertSame(console, ch.readOutbound());
		assertNull(ch.readOutbound());
	}

	@Test
	void liveMessagesAreNotThrottledOrMarkedAsReplay() {
		EmbeddedChannel ch = ready();
		for (int i = 0; i < 12; i++) assertTrue(PendingPacketQueue.enqueue(chat(i)));
		assertTrue(PendingPacketQueue.onAuthenticated(ch, "global"));
		ch.runPendingTasks();
		for (int i = 0; i < 12; i++) expect(ch, i, false);
		assertNull(ch.readOutbound());
	}

	@Test
	void sameRouteLoginReplaysInOrderBeforeLiveMessages() {
		EmbeddedChannel old = ready();
		assertTrue(PendingPacketQueue.onConnectionLost(old));
		assertTrue(PendingPacketQueue.enqueue(chat(0)));
		EmbeddedChannel next = connect();
		for (int i = 1; i < 6; i++) assertTrue(PendingPacketQueue.enqueue(chat(i)));
		assertFalse(PendingPacketQueue.isReady(next));
		next.runPendingTasks();
		assertNull(next.readOutbound());
		assertTrue(PendingPacketQueue.onAuthenticated(next, "global"));
		assertTrue(PendingPacketQueue.enqueue(chat(6)));
		next.runPendingTasks();
		for (int i = 0; i < 5; i++) expect(next, i, true);
		advance(next, 249);
		assertNull(next.readOutbound());
		advance(next, 1);
		expect(next, 5, true);
		expect(next, 6, false);
		assertNull(next.readOutbound());
	}

	@Test
	void routeChangeDropsChatButNotOtherActivity() {
		EmbeddedChannel old = ready();
		assertTrue(PendingPacketQueue.onConnectionLost(old));
		assertTrue(PendingPacketQueue.enqueue(chat(1)));
		var console = new ConsoleLogBatchPacket(List.of("test"));
		assertTrue(PendingPacketQueue.enqueue(console));
		EmbeddedChannel next = connect();
		assertTrue(PendingPacketQueue.onAuthenticated(next, "other"));
		assertFalse(PendingPacketQueue.enqueue(chat(2)));
		assertFalse(PendingPacketQueue.onAuthenticated(old, "global"));
		assertFalse(PendingPacketQueue.onConnectionLost(old));
		assertTrue(PendingPacketQueue.isReady(next));
		next.runPendingTasks();
		assertSame(console, next.readOutbound());
		assertNull(next.readOutbound());
	}

	@Test
	void reloadIgnoresStaleOwnerEvenWhenEndpointNameIsReused() {
		EmbeddedChannel old = ready();
		assertTrue(PendingPacketQueue.enqueue(chat(1)));
		long previous = owner;
		owner = PendingPacketQueue.onClientIdentity("primary");
		assertFalse(PendingPacketQueue.onConnecting(old, previous));
		assertFalse(PendingPacketQueue.enqueue(chat(2), previous));
		EmbeddedChannel next = ready();
		PendingPacketQueue.discard(previous);
		old.runPendingTasks();
		assertNull(old.readOutbound());
		next.runPendingTasks();
		expect(next, 1, true);
		assertNull(next.readOutbound());
	}

	@Test
	void boundedFifoEvictsOldest() {
		assertTrue(PendingPacketQueue.onConnectionLost(ready()));
		for (int i = 0; i < 2001; i++) assertTrue(PendingPacketQueue.enqueue(chat(i)));
		EmbeddedChannel next = ready();
		next.runPendingTasks();
		expect(next, 1, true);
	}

	@Test
	void failedWriteRetriesWithoutOvertakingOrPinging() {
		EmbeddedChannel ch = ready(new ChannelOutboundHandlerAdapter() {
			private boolean failed;

			@Override
			public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
				if (!failed) {
					failed = true;
					promise.setFailure(new IllegalStateException("test"));
				} else {
					ctx.write(msg, promise);
				}
			}
		});
		assertTrue(PendingPacketQueue.enqueue(chat(1)));
		assertTrue(PendingPacketQueue.enqueue(chat(2)));
		ch.runPendingTasks();
		assertNull(ch.readOutbound());
		advance(ch, 250);
		expect(ch, 1, true);
		expect(ch, 2, false);
		assertNull(ch.readOutbound());
	}

	@Test
	void lateSuccessOnOldChannelCannotConsumeTheReplacementWritersHead() {
		List<ChannelPromise> pending = new ArrayList<>();
		EmbeddedChannel old = ready(new ChannelOutboundHandlerAdapter() {
			@Override
			public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
				pending.add(promise);
			}
		});
		// Same text and author in one event-loop turn. Only the first write has started.
		assertTrue(PendingPacketQueue.enqueue(chat(1)));
		assertTrue(PendingPacketQueue.enqueue(chat(2)));
		old.runPendingTasks();
		assertEquals(1, pending.size());
		assertTrue(PendingPacketQueue.onConnectionLost(old));
		EmbeddedChannel next = ready();
		pending.getFirst().setSuccess();
		old.runPendingTasks();
		assertTrue(PendingPacketQueue.enqueue(chat(3)));
		next.runPendingTasks();
		expect(next, 1, true);
		expect(next, 2, true);
		expect(next, 3, false);
		assertNull(next.readOutbound());
		assertEquals(1, pending.size());
	}

	@Test
	void delayedReplayCannotCrossRouteChangeOrReturnWhenTheOldRouteIsRestored() {
		assertTrue(PendingPacketQueue.onConnectionLost(ready()));
		for (int i = 0; i < 6; i++) assertTrue(PendingPacketQueue.enqueue(chat(i)));
		EmbeddedChannel draining = ready();
		draining.runPendingTasks();
		for (int i = 0; i < 5; i++) expect(draining, i, true);
		assertNull(draining.readOutbound());
		assertTrue(PendingPacketQueue.onConnectionLost(draining));

		EmbeddedChannel changed = connect();
		assertTrue(PendingPacketQueue.onAuthenticated(changed, "other"));
		var fresh = new PublicPlayerChat(new UUID(0, 6), "other", new UUID(1, 1), "Alice", "Alice", "", "same text");
		assertTrue(PendingPacketQueue.enqueue(fresh));
		advance(draining, 250);
		assertNull(draining.readOutbound());
		changed.runPendingTasks();
		assertSame(fresh, changed.readOutbound());
		assertNull(changed.readOutbound());

		assertTrue(PendingPacketQueue.onConnectionLost(changed));
		EmbeddedChannel restored = ready();
		assertTrue(PendingPacketQueue.enqueue(chat(7)));
		restored.runPendingTasks();
		expect(restored, 7, false);
		assertNull(restored.readOutbound());
	}

	@Test
	void oldWriteFailureCannotReinsertAfterIdentityChange() {
		List<ChannelPromise> pending = new ArrayList<>();
		EmbeddedChannel old = ready(new ChannelOutboundHandlerAdapter() {
			@Override
			public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
				pending.add(promise);
			}
		});
		assertTrue(PendingPacketQueue.enqueue(chat(1)));
		old.runPendingTasks();
		assertEquals(1, pending.size());
		owner = PendingPacketQueue.onClientIdentity("different");
		assertFalse(PendingPacketQueue.enqueue(chat(2)));
		EmbeddedChannel current = ready();
		pending.getFirst().setFailure(new IllegalStateException("test"));
		advance(old, 500);
		assertTrue(PendingPacketQueue.enqueue(chat(3)));
		current.runPendingTasks();
		expect(current, 3, false);
		assertNull(current.readOutbound());
	}
}
