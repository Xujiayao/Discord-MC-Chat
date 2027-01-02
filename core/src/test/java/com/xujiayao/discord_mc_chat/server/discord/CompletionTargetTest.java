package com.xujiayao.discord_mc_chat.server.discord;

import com.xujiayao.discord_mc_chat.network.NetworkManager;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks explicit server selection and per-server permission resolution for suggestions.
 *
 * @author Xujiayao
 */
class CompletionTargetTest {
	@Test void onlyExplicitAllTargetsCanFanOut() {
		var first = new EmbeddedChannel();
		var second = new EmbeddedChannel();
		try {
			NetworkManager.addClientChannel(first, "SMP");
			NetworkManager.addClientChannel(second, "CMP");
			Map<String, Integer> levels = Map.of("SMP", 4, "CMP", 1);
			assertEquals(Map.of("CMP", 1), DiscordEventHandler.targetLevels("CMP", levels::get));
			assertEquals(levels, DiscordEventHandler.targetLevels("all_online_clients", levels::get));
			assertTrue(DiscordEventHandler.targetLevels(null, levels::get).isEmpty());
			assertTrue(DiscordEventHandler.targetLevels("offline", levels::get).isEmpty());
		} finally {
			NetworkManager.clear();
			first.finishAndReleaseAll();
			second.finishAndReleaseAll();
		}
	}
}
