package com.xujiayao.discord_mc_chat.config;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xujiayao.discord_mc_chat.Constants.YAML_MAPPER;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks the shipped resources after Gradle processing in both supported locales.
 *
 * @author Xujiayao
 */
class LocalizedResourcesTest {
	private static final Pattern SLOT = Pattern.compile("\\{([a-z_0-9]*)}");

	private JsonNode load(String folder, String locale) throws IOException {
		try (var stream = getClass().getResourceAsStream("/" + folder + "/" + locale + ".yml")) {
			assertNotNull(stream);
			return YAML_MAPPER.readTree(stream);
		}
	}

	@Test
	void allInternalTranslationsUseMatchingArgumentIndexes() throws IOException {
		checkTree(load("lang", "en_us"), load("lang", "zh_cn"), "lang");
	}

	@Test
	void customMessageNodesAndPlaceholdersMatchAcrossLanguages() throws IOException {
		var english = load("config/custom_messages", "en_us");
		var chinese = load("config/custom_messages", "zh_cn");
		checkTree(english, chinese, "custom");
		for (var root : List.of(english, chinese)) {
			assertEquals(3, root.path("version").asInt());
			assertEquals(Set.of("version", "minecraft_display", "echo_to_source", "discord_to_minecraft",
					"minecraft_events", "minecraft_to_discord", "bot_activity", "channel_topics", "voice_channels",
					"mspt_monitoring", "console_forwarding"), root.propertyNames());
			var events = root.path("minecraft_events");
			assertEquals(Set.of("started", "stopped"), events.path("server").propertyNames());
			for (String name : Set.of("task", "challenge", "goal")) {
				String text = events.path("player").path("advancement").path(name).asString();
				assertEquals(2, text.split("\n", -1).length);
				assertFalse(text.contains("\\n"));
			}
		}
	}

	private static void checkTree(JsonNode a, JsonNode b, String path) {
		assertEquals(a.getNodeType(), b.getNodeType(), path);
		if (a.isObject()) {
			assertEquals(a.propertyNames(), b.propertyNames(), path);
			for (String key : a.propertyNames()) checkTree(a.path(key), b.path(key), path + "." + key);
		} else if (a.isArray()) {
			assertEquals(segmentSlots(a, path), segmentSlots(b, path), path);
		} else if (a.isString()) {
			assertEquals(slots(a.asString()), slots(b.asString()), path);
		} else {
			assertEquals("custom.version", path);
		}
	}

	private static List<String> segmentSlots(JsonNode segments, String path) {
		assertFalse(segments.isEmpty(), path);
		List<String> args = new ArrayList<>();
		for (var segment : segments) {
			assertEquals(Set.of("text", "bold", "color"), segment.propertyNames(), path);
			assertTrue(segment.path("bold").isBoolean(), path);
			for (String field : Set.of("text", "color")) {
				assertTrue(segment.path(field).isString(), path);
				for (String slot : slots(segment.path(field).asString())) args.add(field + ":" + slot);
			}
		}
		Collections.sort(args);
		return args;
	}

	private static List<String> slots(String value) {
		var matcher = SLOT.matcher(value);
		List<String> keys = new ArrayList<>();
		while (matcher.find()) keys.add(matcher.group(1).isEmpty() ? String.valueOf(keys.size()) : matcher.group(1));
		Collections.sort(keys);
		return keys;
	}
}
