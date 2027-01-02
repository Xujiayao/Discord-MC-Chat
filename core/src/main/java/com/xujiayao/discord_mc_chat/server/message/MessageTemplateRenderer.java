package com.xujiayao.discord_mc_chat.server.message;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import com.xujiayao.discord_mc_chat.utils.TextSegmentUtils;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders message templates with literal replacements and independently styled copies of the rich body.
 *
 * @author Xujiayao
 */
public final class MessageTemplateRenderer {
	private static final String BODY = "{message}";
	private static final Pattern VARIABLE = Pattern.compile("\\{([a-zA-Z0-9_]+)}");

	private MessageTemplateRenderer() {
	}

	static JsonNode template(String... path) {
		JsonNode node = I18nManager.getCustomMessages();
		if (node == null) return null;
		for (String key : path) node = node.path(key);
		return node;
	}

	public static String minecraftEvent(String key, Map<String, String> values) {
		JsonNode node = template("minecraft_events");
		if (node == null) return "";
		for (String part : key.split("\\.")) node = node.path(part);
		return expand(node.asString(""), values);
	}

	/** Only placeholders in the original template are interpreted. */
	public static String expand(String text, Map<String, String> values) {
		if (text.indexOf('{') < 0) return text;
		return VARIABLE.matcher(text).replaceAll(match -> {
			String value = values.getOrDefault(match.group(1), match.group());
			return value == null ? "" : Matcher.quoteReplacement(value);
		});
	}

	static List<TextSegment> render(JsonNode template, Map<String, String> values, List<TextSegment> body) {
		return render(template, values, values, body, false);
	}

	static List<TextSegment> render(JsonNode template, Map<String, String> textValues, Map<String, String> colors,
	                                List<TextSegment> body, boolean multiline) {
		List<TextSegment> result = new ArrayList<>();
		if (template == null || !template.isArray()) return result;
		for (JsonNode segment : template) {
			String text = segment.path("text").asString("");
			String color = expand(segment.path("color").asString(""), colors);
			boolean bold = segment.path("bold").asBoolean(false);
			int cursor = 0;
			while (body != null) {
				int slot = text.indexOf(BODY, cursor);
				if (slot < 0) break;
				if (slot > cursor) result.add(new TextSegment(expand(text.substring(cursor, slot), textValues), bold, color));
				var copy = TextSegmentUtils.copySegments(body);
				TextSegmentUtils.applyDefaultColor(copy, color);
				if (multiline) {
					result.add(new TextSegment("|", bold, color));
					if (!copy.isEmpty()) copy.getFirst().text = "\n" + copy.getFirst().text;
				}
				result.addAll(copy);
				cursor = slot + BODY.length();
			}
			if (cursor == 0 || cursor < text.length()) {
				result.add(new TextSegment(expand(text.substring(cursor), textValues), bold, color));
			}
		}
		return result;
	}
}
