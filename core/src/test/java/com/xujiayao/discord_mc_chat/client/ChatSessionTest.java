package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.MentionLookup;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.PublicPlayerChat;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChatSessionTest {
	private final EmbeddedChannel channel = new EmbeddedChannel();
	private final long owner = PendingPacketQueue.onClientIdentity("test/a");
	private final LocalRenderProfile profile = new LocalRenderProfile(63, "zh_cn", "UTC", "", Map.of(), Set.of("demo"));

	@AfterEach void cleanup() {
		ChatSession.clear();
		PendingPacketQueue.discard(owner);
		channel.finishAndReleaseAll();
	}

	private void connect(EmbeddedChannel current, boolean publish) {
		assertTrue(PendingPacketQueue.onConnecting(current, owner));
		ChatSession.login(current, "a", publish, true, false, profile);
		assertFalse(ChatSession.current().live());
		assertTrue(PendingPacketQueue.onAuthenticated(current, "a"));
		assertTrue(ChatSession.current().live());
	}

	@Test void noticeOnlyNeverSendsAChatAndNeverReplays() {
		connect(channel, false);
		var state = ChatSession.current();
		var id = UUID.randomUUID();
		var request = new MentionLookup(id, "name", List.of("@test"));
		ChatSession.submit(state, new PublicPlayerChat(id, "a", id, "test", "name", "", "not for transmission"));
		ChatSession.lookup(state, request);
		channel.runPendingTasks();
		assertSame(request, channel.readOutbound());
		assertNull(channel.readOutbound());
		ChatSession.disconnect(channel);
		PendingPacketQueue.onConnectionLost(channel);
		ChatSession.lookup(state, request);
		assertNull(channel.readOutbound());
	}

	@Test void refreshIsNotReconnectAndReusedRoutesDoNotAdoptInFlightCallbacks() {
		connect(channel, true);
		var start = ChatSession.current();
		ChatSession.update(channel, LocalRenderProfile.plain(0));
		assertTrue(start.live());
		assertFalse(ChatSession.current().rendering().enabled());
		ChatSession.update(channel, profile);
		ChatSession.disconnect(channel);
		PendingPacketQueue.onConnectionLost(channel);
		var offline = ChatSession.current();
		assertTrue(offline.rendering().emojis().isEmpty());
		assertFalse(offline.notifySource());
		var packet = new PublicPlayerChat(UUID.randomUUID(), "a", UUID.randomUUID(), "test", "name", "", "approved");
		ChatSession.submit(offline, packet);
		var next = new EmbeddedChannel();
		try {
			connect(next, true);
			ChatSession.submit(start, packet);
			ChatSession.update(channel, LocalRenderProfile.plain(0));
			next.runPendingTasks();
			assertTrue(((PublicPlayerChat) next.readOutbound()).replay);
			assertNull(next.readOutbound());
			assertTrue(ChatSession.current().rendering().enabled());
		} finally {
			next.finishAndReleaseAll();
		}
	}

	@Test void switchingToNoticeOnlyRevokesOldPublicationAndRejectsLateLoginAndDisconnect() {
		connect(channel, true);
		var previous = ChatSession.current();
		var id = UUID.randomUUID();
		var packet = new PublicPlayerChat(id, previous.route(), UUID.randomUUID(), "Alice", "Alice", "", "approved");
		var lookup = new MentionLookup(id, "Alice", List.of("@test"));
		ChatSession.lookup(previous, lookup); // No second path alongside a public destination.
		assertNull(channel.readOutbound());
		ChatSession.disconnect(channel);
		assertTrue(PendingPacketQueue.onConnectionLost(channel));
		var offline = ChatSession.current();
		ChatSession.submit(offline, packet);

		var next = new EmbeddedChannel();
		try {
			assertTrue(PendingPacketQueue.onConnecting(next, owner));
			ChatSession.login(next, "notice-only", false, true, true, profile);
			var current = ChatSession.current();
			ChatSession.lookup(current, lookup); // Not authenticated yet: must not be stored for later.
			assertTrue(PendingPacketQueue.onAuthenticated(next, current.route()));
			ChatSession.login(channel, previous.route(), true, false, false, LocalRenderProfile.plain(0));
			ChatSession.disconnect(channel);
			assertSame(current, ChatSession.current());
			assertTrue(current.live());
			assertTrue(current.personalFilters());
			assertFalse(current.publish());
			ChatSession.submit(offline, packet);
			ChatSession.submit(previous, packet);
			next.runPendingTasks();
			assertNull(next.readOutbound());
			ChatSession.lookup(current, lookup);
			assertSame(lookup, next.readOutbound());
			assertNull(next.readOutbound());
			assertNull(channel.readOutbound());
		} finally {
			next.finishAndReleaseAll();
		}
	}
}
