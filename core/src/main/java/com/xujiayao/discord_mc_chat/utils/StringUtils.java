package com.xujiayao.discord_mc_chat.utils;

import java.util.IllegalFormatException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Formats translated text and escapes control characters for logging.
 *
 * @author Xujiayao
 */
public final class StringUtils {

	private static final Pattern INDEXED_ARGUMENT = Pattern.compile("\\{(0|[1-9][0-9]{0,8})}");
	private static final Pattern INDEXED_PRINTF_PLACEHOLDER = Pattern.compile(".*%\\d+\\$s.*");

	private StringUtils() {
	}

	public static String blankToDefault(String value, String fallback) {
		return value == null || value.isBlank() ? fallback : value;
	}

	/**
	 * Escapes control characters into their literal two-character sequences.
	 */
	public static String escape(String s) {
		StringBuilder sb = new StringBuilder(s.length());
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '\t' -> sb.append("\\t");
				case '\b' -> sb.append("\\b");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\f' -> sb.append("\\f");
				default -> sb.append(c);
			}
		}
		return sb.toString();
	}

	/**
	 * Formats a string with placeholders. Supports DMCC-style sequential <code>{}</code> and indexed
	 * <code>{n}</code> placeholders, plus Minecraft-style sequential <code>%s</code> and indexed
	 * <code>%n$s</code> placeholders.
	 * <p>
	 * Do not mix different styles in the same string.
	 */
	public static String format(String str, Object... args) {
		if (str == null || args == null || args.length == 0) {
			return str;
		}

		if (str.contains("{0}")) {
			return INDEXED_ARGUMENT.matcher(str).replaceAll(match -> {
				int index = Integer.parseInt(match.group(1));
				return index < args.length ? Matcher.quoteReplacement(String.valueOf(args[index])) : match.group();
			});
		}

		if (str.contains("{}")) {
			StringBuilder sb = new StringBuilder(str.length());
			int searchStart = 0;
			int argIndex = 0;

			while (argIndex < args.length) {
				int placeholderIndex = str.indexOf("{}", searchStart);
				if (placeholderIndex == -1) {
					break;
				}

				sb.append(str, searchStart, placeholderIndex);
				sb.append(args[argIndex] == null ? "null" : args[argIndex].toString());

				searchStart = placeholderIndex + 2;
				argIndex++;
			}

			sb.append(str.substring(searchStart));
			return sb.toString();
		}

		if (str.contains("%s") || INDEXED_PRINTF_PLACEHOLDER.matcher(str).matches()) {
			try {
				return String.format(str, args);
			} catch (IllegalFormatException ignored) {
				// A literal '%' in the text, or a placeholder/argument mismatch, must not break the caller:
				// fall back to the unformatted string like every unsupported style above does.
				return str;
			}
		}

		return str;
	}
}
