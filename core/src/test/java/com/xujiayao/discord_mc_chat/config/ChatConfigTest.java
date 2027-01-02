package com.xujiayao.discord_mc_chat.config;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.Set;

import static com.xujiayao.discord_mc_chat.Constants.YAML_MAPPER;
import static org.junit.jupiter.api.Assertions.*;

class ChatConfigTest {
	private JsonNode resource(String path) throws IOException {
		try (var stream = getClass().getResourceAsStream("/config/" + path + ".yml")) {
			assertNotNull(stream);
			return YAML_MAPPER.readTree(stream);
		}
	}

	@Test
	void renderingAndRoutingHaveIndependentSettings() throws IOException {
		for (String mode : Set.of("single_server", "standalone")) {
			var config = resource("config_" + mode);
			assertEquals(3, config.path("version").asInt());
			var parsing = config.path("message_parsing");
			assertFalse(parsing.has("overwrite_minecraft_source_messages"));
			assertFalse(parsing.has("minecraft_to_minecraft"));
			for (String target : Set.of("minecraft_local", "minecraft_relay")) {
				assertEquals(6, parsing.path(target).size());
				for (String key : Set.of("markdown", "mentions", "timestamps", "hyperlinks", "custom_emojis", "unicode_emojis")) {
					assertTrue(parsing.path(target).path(key).isBoolean() && parsing.path(target).path(key).asBoolean());
				}
			}
			assertEquals(mode.equals("standalone"), config.path("broadcasts").path("minecraft_to_minecraft").path("player").path("chat").asBoolean(false));
		}
		var client = resource("config_multi_server_client");
		assertFalse(client.has("message_parsing"));
		assertEquals(1, client.path("version").asInt());
	}

	@Test
	void sameServerAlertsAreOnAndForwardingWithPersonalIgnoresIsOptIn() throws IOException {
		for (String mode : Set.of("single_server", "standalone")) {
			var config = resource("config_" + mode);
			var notifications = config.path("account_linking").path("mention_notifications");
			assertTrue(notifications.path("enable").booleanValue(), mode);
			assertTrue(notifications.path("notify_on_same_server_mentions").booleanValue(), mode);
			assertFalse(config.path("broadcasts").path("forward_chat_when_sender_is_ignored").booleanValue(), mode);
		}
	}

	@Test
	void bothLocalesKeepTheTwoExplicitEchoTemplates() throws IOException {
		for (String lang : Set.of("zh_cn", "en_us")) {
			var messages = resource("custom_messages/" + lang);
			assertEquals(2, messages.path("version").asInt());
			assertFalse(messages.has("overwrite"));
			for (String mode : Set.of("standalone", "single_server")) {
				for (String key : Set.of("user_message", "system_message")) {
					assertTrue(messages.path("echo_to_source").path(mode).path(key).isArray());
					assertTrue(messages.path("xxxxx_to_minecraft").path(key).isArray());
				}
			}
		}
	}
}
