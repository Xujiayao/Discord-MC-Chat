package com.xujiayao.discord_mc_chat.server.message;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Locate opaque HTTP(S) spans before either destination interprets mentions or formatting. Offsets
 * always refer to the original UTF-16 string. Invalid targets stay opaque but are never clickable.
 */
final class ChatLinks {
	// Excluding both brackets from the label prevents repeated rescans of a long run of '['.
	private static final Pattern START = Pattern.compile("(?:\\[([^\\[\\]\\r\\n]*+)]\\()?(<)?https?://", Pattern.CASE_INSENSITIVE);
	// ':' can close a real alias in a path, e.g. https://example.invalid/:panel_cat:.
	private static final String TRAILING = ".,!?;，。！？；：、…*|`";

	private ChatLinks() {
	}

	record Span(int start, int end, String label, String target) {
	}

	static List<Span> scan(String text) {
		List<Span> spans = new ArrayList<>();
		Matcher match = START.matcher(text);
		int cursor = 0;
		while (match.find(cursor)) {
			String label = match.group(1);
			boolean angle = match.group(2) != null;
			int start = match.start() + (label == null ? 0 : label.length() + 3) + (angle ? 1 : 0);
			int end = match.end();
			int round = 0;
			int square = 0;
			while (end < text.length()) {
				char ch = text.charAt(end);
				if (Character.isWhitespace(ch) || Character.isSpaceChar(ch) || ch == '<' || ch == '>' || ch == '"') break;
				if (!angle && label == null && "“”‘’（）【】".indexOf(ch) >= 0) break;
				if (ch == '(') round++;
				if (ch == ')' && --round < 0) break;
				if (ch == '[') square++;
				if (ch == ']' && --square < 0) break;
				end++;
			}
			if (!angle && label == null) {
				while (end > match.end() && TRAILING.indexOf(text.charAt(end - 1)) >= 0) end--;
			}

			String target = text.substring(start, end);
			cursor = end;
			boolean complete = round <= 0 && square <= 0;
			if (angle) {
				if (text.startsWith(">", cursor)) cursor++;
				else complete = false;
			}
			if (label != null) {
				if (text.startsWith(")", cursor)) cursor++;
				else complete = false;
				if (label.isBlank()) complete = false;
			}
			spans.add(new Span(match.start(), cursor, label == null ? target : label,
					complete && clickable(target) ? target : null));
		}
		return spans;
	}

	private static boolean clickable(String address) {
		try {
			URI uri = URI.create(address);
			return uri.getHost() != null && uri.getUserInfo() == null && uri.getPort() <= 65535;
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}
}
