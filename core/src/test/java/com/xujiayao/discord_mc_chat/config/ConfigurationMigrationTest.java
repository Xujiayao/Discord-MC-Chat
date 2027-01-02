package com.xujiayao.discord_mc_chat.config;

import com.xujiayao.discord_mc_chat.utils.YamlUtils;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.List;

import static com.xujiayao.discord_mc_chat.Constants.YAML_MAPPER;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks generated defaults and validates hand-edited permission mappings.
 *
 * @author Xujiayao
 */
class ConfigurationMigrationTest {
	private static ObjectNode template(String mode) throws IOException {
		try (var input = ConfigurationMigrationTest.class.getResourceAsStream("/config/config_" + mode + ".yml")) {
			assertNotNull(input);
			return (ObjectNode) YAML_MAPPER.readTree(input);
		}
	}

	private static ObjectNode configured(ObjectNode template) {
		var config = template.deepCopy();
		if (config.has("discord")) ((ObjectNode) config.at("/discord/bot")).put("token", "test");
		if (config.has("multi_server")) ((ObjectNode) config.at("/multi_server/connection")).put("shared_secret", "test");
		if (config.at("/multi_server/server_name").isString()) ((ObjectNode) config.path("multi_server")).put("server_name", "SMP");
		return config;
	}

	@Test void activeChannelsAndCommandsHaveSeparateDefaults() throws IOException {
		for (String mode : List.of("single_server", "standalone")) {
			var config = template(mode);
			assertTrue(YamlUtils.validate(configured(config), config, true));
			var broadcasts = config.path("broadcasts");
			assertEquals("channel-name-here", config.at("/discord/chat_channel").stringValue());
			assertTrue(broadcasts.at("/discord_to_minecraft/chat").booleanValue());
			assertTrue(broadcasts.at("/discord_to_minecraft/command").booleanValue());
			assertTrue(broadcasts.at("/minecraft_to_discord/player/chat").booleanValue());
			assertEquals("", broadcasts.at("/minecraft_to_discord/player/command").stringValue());
			for (var group : broadcasts.path("minecraft_to_discord")) {
				for (var pair : group.properties()) {
					if (!List.of("chat", "command").contains(pair.getKey())) assertEquals("{chat_channel}", pair.getValue().stringValue());
				}
			}
			if (mode.equals("standalone")) {
				assertFalse(broadcasts.at("/minecraft_to_minecraft/player/command").booleanValue());
				assertEquals("console-dmcc", config.at("/channel_updating/channel_topic_updating/channels/1").stringValue());
			}
			assertFalse(broadcasts.path("echo_player_command_to_source").booleanValue());
			assertTrue(broadcasts.path("echo_player_change_game_mode_to_source").booleanValue());
			assertTrue(config.at("/console_forwarding/enable").booleanValue());
			assertTrue(config.at("/console_forwarding/execute_messages_from_channel").booleanValue());
			assertEquals(-1, config.at("/permissions/command_levels/link").intValue());
			assertEquals("{chat_channel}", config.at("/mspt_monitoring/channel").stringValue());
			assertEquals("{chat_channel}", config.at("/check_for_updates/channel").stringValue());
			assertEquals("{chat_channel}", config.at("/channel_updating/channel_topic_updating/channels/0").stringValue());
		}
	}

	@Test void permissionExamplesAreInactiveAndEveryMappingIsValidated() throws IOException {
		for (String mode : List.of("single_server", "standalone")) {
			var config = template(mode);
			for (String key : List.of("user", "role")) {
				String field = key + "_mappings";
				var active = config.path("permissions").path(field);
				assertTrue(active.isArray() && active.isEmpty());
				var edited = configured(config);
				var list = ((ObjectNode) edited.path("permissions")).putArray(field);
				var row = list.addObject().put(key, "Players").put("op_level", 0);
				if (mode.equals("standalone")) {
					assertFalse(YamlUtils.validate(edited, config, true));
					var overrides = row.putArray("server_overrides");
					assertTrue(YamlUtils.validate(edited, config, true));
					var override = overrides.addObject().put("server", "SMP");
					assertFalse(YamlUtils.validate(edited, config, true));
					override.put("op_level", 2);
				}
				assertTrue(YamlUtils.validate(edited, config, true));
				var second = row.deepCopy();
				list.add(second);
				second.put("op_level", "4");
				assertFalse(YamlUtils.validate(edited, config, true));
				second.put("op_level", 4).put("typo", 1);
				assertFalse(YamlUtils.validate(edited, config, true));
				assertTrue(config.path("permissions").path(field).isEmpty());
			}
		}
	}

	@Test void clientNeedsOnlyCommandLevels() throws IOException {
		var client = template("multi_server_client");
		assertTrue(YamlUtils.validate(configured(client), client, true));
		assertEquals(1, client.path("permissions").size());
		assertEquals(-1, client.at("/permissions/command_levels/link").intValue());
	}
}
