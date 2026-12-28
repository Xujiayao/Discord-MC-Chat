package com.xujiayao.discord_mc_chat.server.discord;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PlayerChatChannelTest {
	@Test
	void numericSelectionNeverResolvesByName() {
		var chosen = channel("123", true);
		var api = cache(chosen, channel("456", true));
		var binding = DiscordManager.resolvePlayerChat(api, " 123 ");
		assertEquals("123", binding.destination());
		assertTrue(binding.accepts("123"));
		assertFalse(binding.accepts("456"));
		assertDisabled(DiscordManager.resolvePlayerChat(cache(null, chosen), "999"));
		assertDisabled(DiscordManager.resolvePlayerChat(api, "9999999999999999999999999999999999"));
	}

	@Test
	void nameMustIdentifyExactlyOneChannelEvenWhenOnlyOneIsWritable() {
		var writable = channel("123", true);
		var readOnly = channel("456", false);
		assertDisabled(DiscordManager.resolvePlayerChat(cache(null), "chat"));
		assertDisabled(DiscordManager.resolvePlayerChat(cache(null, writable, readOnly), "chat"));
		assertDisabled(DiscordManager.resolvePlayerChat(cache(null, writable), "  "));
		assertEquals("123", DiscordManager.resolvePlayerChat(cache(null, writable), " Chat ").destination());
		var input = DiscordManager.resolvePlayerChat(cache(null, readOnly), "chat");
		assertTrue(input.accepts("456"));
		assertFalse(input.accepts("123"));
		assertEquals("", input.destination());
	}

	private static void assertDisabled(DiscordManager.PlayerChatBinding binding) {
		assertEquals("", binding.destination());
		assertFalse(binding.accepts("123"));
		assertFalse(binding.accepts(""));
	}

	// Cache-only doubles: a REST call, initialization or unexpected name fallback fails the test.
	private static JDA cache(TextChannel byId, TextChannel... named) {
		return (JDA) Proxy.newProxyInstance(JDA.class.getClassLoader(), new Class<?>[]{JDA.class}, (_, method, args) -> switch (method.getName()) {
			case "getTextChannelById" -> {
				String id = (String) args[0];
				Long.parseUnsignedLong(id);
				yield byId != null && byId.getId().equals(id) ? byId : null;
			}
			case "getTextChannelsByName" -> {
				assertTrue("chat".equalsIgnoreCase((String) args[0]));
				assertEquals(true, args[1]);
				yield List.of(named);
			}
			default -> throw new AssertionError(method);
		});
	}

	private static TextChannel channel(String id, boolean writable) {
		return (TextChannel) Proxy.newProxyInstance(TextChannel.class.getClassLoader(), new Class<?>[]{TextChannel.class}, (_, method, _) -> switch (method.getName()) {
			case "getId" -> id;
			case "canTalk" -> writable;
			default -> throw new AssertionError(method);
		});
	}
}
