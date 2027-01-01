package com.xujiayao.discord_mc_chat.server;

import com.xujiayao.discord_mc_chat.Constants;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.packets.AuthPackets.HandshakePacket;
import com.xujiayao.discord_mc_chat.network.packets.AuthPackets.LoginSuccessPacket;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets;
import com.xujiayao.discord_mc_chat.network.packets.Packet;
import com.xujiayao.discord_mc_chat.network.serialization.JavaSerializerDecoder;
import com.xujiayao.discord_mc_chat.network.serialization.JavaSerializerEncoder;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.LengthFieldBasedFrameDecoder;
import io.netty.handler.codec.LengthFieldPrepender;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PublicChatTest {
	@Test void routeChangesWithTargetsAndPolicyButNotOrdering() {
		var base = PlayerChatRoute.create("a", "42", List.of("b", "c"), false, false);
		assertEquals(base.key(), PlayerChatRoute.create("a", "42", List.of("c", "b"), true, false).key());
		assertNotEquals(base.key(), PlayerChatRoute.create("d", "42", List.of("b", "c"), false, false).key());
		assertNotEquals(base.key(), PlayerChatRoute.create("a", "43", List.of("b", "c"), false, false).key());
		assertNotEquals(base.key(), PlayerChatRoute.create("a", "42", List.of("bc"), false, false).key());
		assertNotEquals(base.key(), PlayerChatRoute.create("a", "42", List.of("b", "c"), false, true).key());
	}

	@Test void destinationsAndReplayAreIndependent() {
		for (int mask = 0; mask < 32; mask++) {
			var route = PlayerChatRoute.create("a", (mask & 1) != 0 ? "1" : "", (mask & 2) != 0 ? List.of("b") : List.of(),
					(mask & 4) != 0, false);
			var t = PublicChatDispatcher.Targets.forEvent(route, (mask & 8) != 0, (mask & 16) != 0);
			assertEquals((mask & 3) != 0, route.publish());
			assertEquals((mask & 1) == 1, t.discord());
			assertEquals((mask & 2) == 2, t.relay());
			assertEquals((mask & 12) == 4, t.sourceNotice());
			assertEquals((mask & 26) == 18, t.relayNotice());
		}
	}

	@Test void relaySnapshotExcludesSourceAndDoesNotFollowAReusedServerName() {
		var source = new EmbeddedChannel();
		var old = new EmbeddedChannel();
		var replacement = new EmbeddedChannel();
		var inactive = new EmbeddedChannel();
		try {
			NetworkManager.addClientChannel(source, "a");
			NetworkManager.addClientChannel(old, "b");
			NetworkManager.addClientChannel(inactive, "c");
			inactive.close().syncUninterruptibly();
			var captured = NetworkManager.chatDestinations("a");
			assertEquals(List.of(old), captured);
			NetworkManager.removeClientChannel(old);
			old.close().syncUninterruptibly();
			NetworkManager.addClientChannel(replacement, "b");
			assertEquals(List.of(replacement), NetworkManager.chatDestinations("a"));
			assertSame(old, captured.getFirst());
			assertFalse(captured.getFirst().isActive());
		} finally {
			for (var channel : List.of(source, old, replacement, inactive)) {
				NetworkManager.removeClientChannel(channel);
				channel.finishAndReleaseAll();
			}
		}
	}

	@Test void retriesHaveTheSameIdentityButRepeatedTextDoesNot() {
		try (var hub = new PublicChatDispatcher()) {
			UUID id = UUID.randomUUID();
			assertTrue(hub.claim("a", id));
			assertFalse(hub.claim("a", id));
			assertTrue(hub.claim("b", id));
			assertTrue(hub.claim("a", UUID.randomUUID()));
		}
	}

	@Test void replayDuplicatesDoNotConsumeOrExtendTheDeduplicationWindow() {
		try (var hub = new PublicChatDispatcher()) {
			for (int i = 0; i < 8192; i++) assertTrue(hub.claim("a", new UUID(0, i)));
			assertFalse(hub.claim("a", new UUID(0, 0)));
			assertTrue(hub.claim("a", new UUID(0, 8192)));
			assertFalse(hub.claim("a", new UUID(0, 1)));
			assertTrue(hub.claim("a", new UUID(0, 0)));
		}
	}

	@Test void currentCodecAcceptsAllChatPayloads() {
		var handshake = roundTrip(new HandshakePacket("SMP", Constants.VERSION, "26.4.1"));
		assertEquals(Constants.VERSION, handshake.dmccVersion);
		assertEquals(Constants.GIT_COMMIT, handshake.gitCommit);
		assertEquals(Constants.BUILD.dirty(), handshake.gitDirty);
		assertEquals(ChatPackets.PROTOCOL, handshake.chatProtocol);
		var profile = new LocalRenderProfile(63, "zh_cn", "Asia/Shanghai", "点击", Map.of("a", new LocalRenderProfile.Alias("A", "red")), Set.of("test"));
		var login = roundTrip(new LoginSuccessPacket("zh_cn", "channel", true, true, false, profile, false, false, "none"));
		assertEquals(ChatPackets.PROTOCOL, login.chatProtocol);
		assertEquals(profile, login.profile);
		assertEquals(profile, roundTrip(new ChatPackets.ProfileUpdate(profile)).profile);
		var event = new ChatPackets.PublicPlayerChat(UUID.randomUUID(), "channel", UUID.randomUUID(), "a", "b", "", "玩家 😘");
		var copy = roundTrip(event.asReplay());
		assertTrue(copy.replay);
		assertFalse(event.replay);
		assertEquals(event.id, copy.id);
		assertEquals(event.body, copy.body);
		var notice = new ChatPackets.SourceMentionNotice(event.id, "通知", "title", Set.of("b"), false);
		assertEquals(notice.recipients, roundTrip(notice).recipients);
		var lookup = new ChatPackets.MentionLookup(event.id, "A", List.of("@Example"));
		assertEquals(lookup.tokens, roundTrip(lookup).tokens);
	}

	private static <T extends Packet> T roundTrip(T value) {
		var channel = new EmbeddedChannel(new LengthFieldBasedFrameDecoder(1048576, 0, 4, 0, 4),
				new LengthFieldPrepender(4), new JavaSerializerDecoder(), new JavaSerializerEncoder());
		try {
			assertTrue(channel.writeOutbound(value));
			ByteBuf frame;
			while ((frame = channel.readOutbound()) != null) channel.writeInbound(frame);
			T result = channel.readInbound();
			assertNotNull(result);
			assertEquals(value.getClass(), result.getClass());
			assertNull(channel.readInbound());
			return result;
		} finally {
			channel.finishAndReleaseAll();
		}
	}
}
