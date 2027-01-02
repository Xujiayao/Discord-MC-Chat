package com.xujiayao.discord_mc_chat.server.message;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import com.xujiayao.discord_mc_chat.utils.StringUtils;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

import static com.xujiayao.discord_mc_chat.Constants.YAML_MAPPER;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises template expansion without a live Minecraft server or Discord connection.
 *
 * @author Xujiayao
 */
class MessageRenderingTest {
	@Test
	void indexedArgumentsStayLiteral() {
		assertEquals("name {1} / $1\\ / name {1}", StringUtils.format("{0} / {1} / {0}", "name {1}", "$1\\"));
		assertEquals("Y X {8} {9999999999999999}", StringUtils.format("{1} {0} {8} {9999999999999999}", "X", "Y"));
		assertEquals("{} / null", StringUtils.format("{} / {}", "{}", null));
		assertEquals("next / first", StringUtils.format("%2$s / %1$s", "first", "next"));
	}

	@Test
	void messageSlotsUseTheOriginalTemplateAndCopyTheBody() throws Exception {
		var field = I18nManager.class.getDeclaredField("customMessages");
		field.setAccessible(true);
		Object original = field.get(null);
		try {
			field.set(null, YAML_MAPPER.readTree("""
				minecraft_display:
				  user_message:
				    - { text: "{effective_name}:A{message}B{message}C", color: "{role_color}", bold: true }
				    - { text: "{message}", color: red, bold: false }
				discord_to_minecraft:
				  response:
				    - { text: "{effective_name}:A{message}B{message}C", color: "{role_color}", bold: true }
				    - { text: "{message}", color: red, bold: false }
				  command:
				    - { text: "{effective_name} {command}", color: "{role_color}", bold: false }
				"""));
			String name = "{message}{role_color}$1\\";
			var body = new TextSegment("abc");
			body.clickUrl = "https://example.org";
			body.hoverText = "hover";
			var mc = MinecraftMessageParser.buildUserMessageSegments("SMP", name, "blue", List.of(body));
			var reply = MessageTemplateRenderer.render(MessageTemplateRenderer.template("discord_to_minecraft", "response"),
					Map.of("effective_name", name), Map.of("role_color", "blue"), List.of(body), false);
			for (var result : List.of(mc, reply)) {
				assertEquals(name + ":AabcBabcCabc", TextSegment.toPlainText(result));
				assertEquals(6, result.size());
				assertTrue(result.getFirst().bold);
				assertFalse(result.get(1).bold);
				assertEquals("blue", result.get(1).color);
				assertEquals("red", result.getLast().color);
				assertNotSame(result.get(1), result.get(3));
			}
			assertNull(body.color);
			assertEquals(body.clickUrl, mc.get(1).clickUrl);
			assertEquals(body.hoverText, mc.getLast().hoverText);
			assertEquals("{command} sample", TextSegment.toPlainText(DiscordMessageParser.buildCommandSegments("{command}", "blue", "sample")));
		} finally {
			field.set(null, original);
		}
	}

	@Test
	void allShippedCustomMessagesRenderInBothLanguages() throws Exception {
		for (String locale : List.of("en_us", "zh_cn")) {
			try (var stream = getClass().getResourceAsStream("/config/custom_messages/" + locale + ".yml")) {
				assertNotNull(stream);
				var root = YAML_MAPPER.readTree(stream);
				assertEquals(47, renderAll(root, locale));
			}
		}
	}

	private static int renderAll(JsonNode node, String path) {
		if (node.isObject()) {
			int total = 0;
			for (String key : node.propertyNames()) {
				if (!key.equals("version")) total += renderAll(node.path(key), path + "." + key);
			}
			return total;
		}
		var values = Map.ofEntries(Map.entry("server", "SMP"), Map.entry("effective_name", "Alex"),
				Map.entry("display_name", "Alex"), Map.entry("message", "abc"), Map.entry("server_color", "blue"),
				Map.entry("role_color", "white"), Map.entry("action", "waves"), Map.entry("title", "title"),
				Map.entry("description", "desc"), Map.entry("death_message", "died"), Map.entry("mode", "survival"),
				Map.entry("emoji", "star"), Map.entry("command", "help"), Map.entry("online_server_count", "2"),
				Map.entry("online_player_count", "3"), Map.entry("max_player_count", "20"), Map.entry("players_ever_joined", "7"),
				Map.entry("online_server_list", "SMP, CMP"), Map.entry("server_started_time", "1"), Map.entry("last_update_time", "2"),
				Map.entry("threshold", "50"), Map.entry("mspt", "40"), Map.entry("next_check_time", "3"));
		String output;
		if (node.isArray()) {
			var rendered = MessageTemplateRenderer.render(node, values, List.of(new TextSegment("abc")));
			for (var segment : rendered) assertTrue(segment.color.matches("[a-z_]+|#[0-9A-Fa-f]{6}"), path);
			output = TextSegment.toPlainText(rendered);
		} else {
			output = MessageTemplateRenderer.expand(node.asString(), values);
		}
		assertFalse(output.isBlank() || output.contains("{"), path + ": " + output);
		return 1;
	}

	@Test
	void namedValuesStayLiteralInWebhookMessages() {
		var values = Map.of("message", "{display_name} $1\\", "display_name", "{message}");
		assertEquals("<{message}> {display_name} $1\\ {unknown}",
				MessageTemplateRenderer.expand("<{display_name}> {message} {unknown}", values));
	}

	@Test
	void multilineAndAdjacentSlotsKeepTheirOriginalStyle() {
		var template = YAML_MAPPER.readTree("[{text: '{message}{message}', bold: true, color: green}]");
		var segment = new TextSegment("first\nsecond", false, "yellow");
		var result = MessageTemplateRenderer.render(template, Map.of(), Map.of(), List.of(segment), true);
		assertEquals("|\nfirst\nsecond|\nfirst\nsecond", TextSegment.toPlainText(result));
		assertEquals("first\nsecond", segment.text);
		assertEquals("green", result.getFirst().color);
		assertTrue(result.getFirst().bold);
		assertEquals("yellow", result.getLast().color);
		assertFalse(result.getLast().bold);
		assertTrue(MessageTemplateRenderer.render(null, Map.of(), List.of(segment)).isEmpty());
	}
}
