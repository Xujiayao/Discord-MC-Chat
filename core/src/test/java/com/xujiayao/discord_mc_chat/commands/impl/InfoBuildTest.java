package com.xujiayao.discord_mc_chat.commands.impl;

import com.xujiayao.discord_mc_chat.BuildInfo;
import com.xujiayao.discord_mc_chat.Constants;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager.ClientInfo;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Info.RequestPacket;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Info.ResponsePacket;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class InfoBuildTest {
	private static final BuildInfo HUB = new BuildInfo("a".repeat(40), false);

	private static ResponsePacket response() {
		return new ResponsePacket("untrusted", 37, "26.4.1", 0, 20, Map.of(), 0, 20, 2, 1, 0, 0);
	}

	@Test void commonInfoLineIncludesLocalBuildWithoutAnActiveConnection() {
		assertTrue(I18nManager.loadInternalTranslationsOnly());
		var reply = new AtomicReference<String>();
		new InfoCommand().execute(reply::set);
		assertTrue(reply.get().contains(Constants.VERSION_DISPLAY));
	}

	@Test void warnsOnlyForKnownDifferencesAndKeepsTheStatusFieldsAligned() {
		assertTrue(I18nManager.loadInternalTranslationsOnly());
		var clients = Map.of("SMP", new ClientInfo(response(), HUB), "Old", new ClientInfo(response(), BuildInfo.UNKNOWN),
				"CMP", new ClientInfo(response(), new BuildInfo("b".repeat(40), true)));
		String text = InfoCommand.formatClients(clients, HUB);
		assertTrue(text.contains("[CMP] (bbbbbbbb-dirty) ⚠"));
		assertTrue(text.contains("[Old] (unknown)\n"));
		assertTrue(text.contains("[SMP] (aaaaaaaa)\n"));
		assertTrue(text.indexOf("[CMP]") < text.indexOf("[Old]"));
		assertTrue(text.contains("37ms") && text.contains("26.4.1") && !text.contains("{}"));
		assertTrue(text.contains(I18nManager.getDmccTranslation("commands.info.server_part.build_mismatch")));
		assertFalse(InfoCommand.formatClients(clients, BuildInfo.UNKNOWN).contains("⚠"));
	}

	@Test void reconnectCannotBorrowPreviousBuildOrTrustAPacketName() {
		var old = new EmbeddedChannel();
		var replacement = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
			@Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
				var reply = new ResponsePacket(((RequestPacket) msg).requestId, "untrusted", 37, response());
				NetworkManager.cacheInfoResponse(old, HUB, reply);
				NetworkManager.cacheInfoResponse(ctx.channel(), BuildInfo.UNKNOWN, reply);
				promise.setSuccess();
			}
		});
		try {
			NetworkManager.addClientChannel(old, "SMP");
			NetworkManager.removeClientChannel(old);
			NetworkManager.addClientChannel(replacement, "SMP");
			var snapshot = NetworkManager.requestClientInfo(0);
			assertEquals(1, snapshot.size());
			assertEquals(BuildInfo.UNKNOWN, snapshot.get("SMP").build());
			assertEquals("SMP", snapshot.get("SMP").packet().serverName);
			assertEquals("SMP", NetworkManager.requestInfoSnapshot(0).get("SMP").serverName);
		} finally {
			NetworkManager.removeClientChannel(old);
			NetworkManager.removeClientChannel(replacement);
			old.finishAndReleaseAll();
			replacement.finishAndReleaseAll();
		}
	}
}
