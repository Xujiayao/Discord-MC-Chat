package com.xujiayao.discord_mc_chat.server.message;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import com.xujiayao.discord_mc_chat.utils.EmojiUtils;
import com.xujiayao.discord_mc_chat.utils.TextSegmentUtils;
import net.fellbaum.jemoji.EmojiManager;
import net.fellbaum.jemoji.IndexedEmoji;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Provides shared timestamp, token and link handling for both message directions.
 *
 * @author Xujiayao
 */
final class MessageParserCommon {

	private static final Pattern DISCORD_TIMESTAMP_PATTERN = Pattern.compile("<t:(\\d+)(?::([tTdDfFRsS]))?>");
	private static final Pattern LINK_TOKEN_PATTERN = Pattern.compile("\\[([^]]+)]\\(<?(https?://[^>\\s)]+)>?\\)");
	private static final Pattern HEADING_LINE_PATTERN = Pattern.compile("^#{1,6}\\s+\\S.*$");
	private static final Pattern BARE_URL_PATTERN = Pattern.compile("(https?://[^\\s*|~`<>)\\]]+)");
	private static final String URL_COLOR = "#3366CC";

	// DateTimeFormatter is immutable and thread-safe, so these can be shared across calls.
	private static final DateTimeFormatter SHORT_TIME_FORMATTER = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT);
	private static final DateTimeFormatter MEDIUM_TIME_FORMATTER = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM);
	private static final DateTimeFormatter SHORT_DATE_FORMATTER = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT);
	private static final DateTimeFormatter LONG_DATE_FORMATTER = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG);
	private static final DateTimeFormatter SHORT_SHORT_DATE_TIME_FORMATTER = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.SHORT);
	private static final DateTimeFormatter SHORT_MEDIUM_DATE_TIME_FORMATTER = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.MEDIUM);
	private static final DateTimeFormatter FULL_SHORT_DATE_TIME_FORMATTER = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.FULL, FormatStyle.SHORT);
	private static final DateTimeFormatter LONG_SHORT_DATE_TIME_FORMATTER = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG, FormatStyle.SHORT);

	private MessageParserCommon() {
	}

	static List<TextSegment> splitSegmentsByTimestamp(List<TextSegment> segments) {
		return splitSegmentsByTimestamp(segments, Timing.server());
	}

	/** Capture the clock once per message, not per token or recipient. */
	record Timing(Locale locale, ZoneId zone, long now, boolean local) {
		static Timing server() {
			return new Timing(getDmccLocale(), ZoneId.systemDefault(), Instant.now().getEpochSecond(), false);
		}
	}

	static List<TextSegment> splitSegmentsByTimestamp(List<TextSegment> segments, Timing timing) {
		return splitSegments(segments, DISCORD_TIMESTAMP_PATTERN, (segment, matcher) -> {
			String timestamp;
			try {
				long epoch = Long.parseLong(matcher.group(1));
				timestamp = "[" + formatDiscordTimestamp(epoch, matcher.group(2), timing) + "]";
			} catch (Exception ignored) {
				return null;
			}
			TextSegment ts = TextSegmentUtils.copySegment(segment, timestamp);
			ts.color = "yellow";
			return ts;
		});
	}

	static List<TextSegment> splitSegmentsByMarkdownLink(List<TextSegment> segments) {
		return splitSegments(segments, LINK_TOKEN_PATTERN, (segment, matcher) ->
				buildLinkSegment(segment, matcher.group(1), matcher.group(2)));
	}

	static List<TextSegment> splitSegmentsByBareUrl(List<TextSegment> segments) {
		return splitSegments(segments, BARE_URL_PATTERN, (segment, matcher) ->
				buildLinkSegment(segment, matcher.group(1), matcher.group(1)));
	}

	/**
	 * Splits every segment on the Unicode emoji sequences jemoji knows. Jemoji matches the longest known
	 * sequence, so variation selectors, skin tones, keycaps and ZWJ sequences stay intact instead of being
	 * cut into single code points (which used to hit alias-less unqualified variants and throw).
	 */
	static List<TextSegment> splitSegmentsByUnicodeEmoji(List<TextSegment> segments) {
		List<TextSegment> out = new ArrayList<>();
		for (TextSegment segment : segments) {
			if (segment.clickUrl != null || segment.text == null || segment.text.isEmpty()) {
				out.add(segment);
				continue;
			}

			String text = segment.text;
			int cursor = 0;
			for (IndexedEmoji hit : EmojiManager.extractEmojisInOrderWithIndex(text)) {
				int start = hit.getCharIndex();
				int end = hit.getEndCharIndex();
				if (start > cursor) {
					out.add(TextSegmentUtils.copySegment(segment, text.substring(cursor, start)));
				}

				TextSegment emojiSegment = TextSegmentUtils.copySegment(segment, EmojiUtils.preferredDiscordAlias(hit.getEmoji()));
				emojiSegment.color = "yellow";
				out.add(emojiSegment);
				cursor = end;
			}

			if (cursor == 0) {
				out.add(segment);
			} else if (cursor < text.length()) {
				out.add(TextSegmentUtils.copySegment(segment, text.substring(cursor)));
			}
		}
		return out;
	}

	private static TextSegment buildLinkSegment(TextSegment source, String text, String url) {
		return buildLinkSegment(source, text, url, I18nManager.getDmccTranslation("discord.message_parser.click_to_open_link"));
	}

	static TextSegment buildLinkSegment(TextSegment source, String text, String url, String hover) {
		TextSegment link = TextSegmentUtils.copySegment(source, text);
		link.clickUrl = url;
		link.underlined = true;
		link.color = URL_COLOR;
		link.hoverText = hover.isBlank() ? null : hover;
		return link;
	}

	/**
	 * Splits every segment on {@code pattern}, copying the surrounding plain text as-is and letting
	 * {@code factory} build each matched token. Returning {@code null} from the factory skips that
	 * match entirely, so the matched text stays part of the surrounding plain text.
	 */
	static List<TextSegment> splitSegments(List<TextSegment> segments, Pattern pattern, TokenFactory factory) {
		List<TextSegment> out = new ArrayList<>();
		for (TextSegment segment : segments) {
			if (segment.clickUrl != null || segment.text == null || segment.text.isEmpty()) {
				out.add(segment);
				continue;
			}
			Matcher matcher = pattern.matcher(segment.text);
			int cursor = 0;
			while (matcher.find()) {
				TextSegment token = factory.create(segment, matcher);
				if (token == null) {
					continue;
				}
				if (matcher.start() > cursor) {
					out.add(TextSegmentUtils.copySegment(segment, segment.text.substring(cursor, matcher.start())));
				}
				out.add(token);
				cursor = matcher.end();
			}
			if (cursor == 0) {
				out.add(segment);
			} else if (cursor < segment.text.length()) {
				out.add(TextSegmentUtils.copySegment(segment, segment.text.substring(cursor)));
			}
		}
		return out;
	}

	/** Converts a matched token into a styled text segment. */
	@FunctionalInterface
	interface TokenFactory {
		TextSegment create(TextSegment source, Matcher matcher);
	}

	static boolean isUnderscoreDelimiter(String delimiter) {
		return "_".equals(delimiter) || "__".equals(delimiter);
	}

	static boolean isMarkdownHeadingLine(String line) {
		return line != null && !line.isEmpty() && HEADING_LINE_PATTERN.matcher(line.stripLeading()).matches();
	}

	static boolean isMarkdownQuoteLine(String line) {
		if (line == null || line.isEmpty()) {
			return false;
		}
		String stripped = line.stripLeading();
		return !stripped.isEmpty() && stripped.charAt(0) == '>';
	}

	static boolean isInsideDiscordAliasEmoji(String text, int index, Pattern discordAliasEmojiPattern) {
		if (index <= 0 || index >= text.length()) {
			return false;
		}
		int leftColon = text.lastIndexOf(':', index);
		if (leftColon < 0) {
			return false;
		}
		int rightColon = text.indexOf(':', index);
		if (rightColon < 0 || rightColon <= leftColon + 1) {
			return false;
		}
		if (index <= leftColon || index >= rightColon) {
			return false;
		}
		String candidate = text.substring(leftColon, rightColon + 1);
		return discordAliasEmojiPattern.matcher(candidate).matches();
	}

	static String formatDiscordTimestamp(long epoch, String style) {
		return formatDiscordTimestamp(epoch, style, Timing.server());
	}

	private static String formatDiscordTimestamp(long epoch, String style, Timing timing) {
		Instant instant = Instant.ofEpochSecond(epoch);
		Locale locale = timing.locale();
		ZoneId zone = timing.zone();

		if (style == null) {
			style = "f";
		}

		return switch (style) {
			case "t" -> SHORT_TIME_FORMATTER.withLocale(locale).format(instant.atZone(zone));
			case "T" -> MEDIUM_TIME_FORMATTER.withLocale(locale).format(instant.atZone(zone));
			case "d" -> SHORT_DATE_FORMATTER.withLocale(locale).format(instant.atZone(zone));
			case "D" -> LONG_DATE_FORMATTER.withLocale(locale).format(instant.atZone(zone));
			case "s" -> SHORT_SHORT_DATE_TIME_FORMATTER.withLocale(locale).format(instant.atZone(zone));
			case "S" -> SHORT_MEDIUM_DATE_TIME_FORMATTER.withLocale(locale).format(instant.atZone(zone));
			case "F" -> FULL_SHORT_DATE_TIME_FORMATTER.withLocale(locale).format(instant.atZone(zone));
			case "R" -> formatRelativeTime(timing.now() - epoch, timing);
			default -> LONG_SHORT_DATE_TIME_FORMATTER.withLocale(locale).format(instant.atZone(zone));
		};
	}

	private static String formatRelativeTime(long diffSeconds, Timing timing) {
		boolean past = diffSeconds >= 0;
		long abs = Math.abs(diffSeconds);

		String unitKey;
		long value;
		if (abs < 60) {
			value = abs;
			unitKey = "second";
		} else if (abs < 3600) {
			value = abs / 60;
			unitKey = "minute";
		} else if (abs < 86400) {
			value = abs / 3600;
			unitKey = "hour";
		} else if (abs < 2592000) {
			value = abs / 86400;
			unitKey = "day";
		} else if (abs < 31536000) {
			value = abs / 2592000;
			unitKey = "month";
		} else {
			value = abs / 31536000;
			unitKey = "year";
		}

		// A local renderer must not read a global translation table from a different login generation.
		if (timing.local()) {
			if ("zh".equals(timing.locale().getLanguage())) {
				String unit = switch (unitKey) {
					case "second" -> "秒";
					case "minute" -> "分钟";
					case "hour" -> "小时";
					case "day" -> "天";
					case "month" -> "个月";
					default -> "年";
				};
				return value + unit + (past ? "前" : "后");
			}
			String amount = value + " " + unitKey + (value == 1 ? "" : "s");
			return past ? amount + " ago" : "in " + amount;
		}

		String unitTranslationKey = String.format(
				"discord.message_parser.relative.units.%s.%s",
				unitKey,
				value == 1 ? "one" : "other"
		);
		String unit = I18nManager.getDmccTranslation(unitTranslationKey);
		return past
				? I18nManager.getDmccTranslation("discord.message_parser.relative.past", value, unit)
				: I18nManager.getDmccTranslation("discord.message_parser.relative.future", value, unit);
	}

	private static Locale getDmccLocale() {
		String languageCode = I18nManager.getLanguage();
		if (languageCode == null || languageCode.isBlank()) {
			return Locale.ENGLISH;
		}
		String tag = languageCode.replace('_', '-');
		Locale locale = Locale.forLanguageTag(tag);
		if (locale.getLanguage().isBlank()) {
			return Locale.ENGLISH;
		}
		return locale;
	}

	/** Formatting flags active at the current text position. */
	static class MarkdownState {
		boolean bold;
		boolean italic;
		boolean underlined;
		boolean strikethrough;
		boolean obfuscated;
		String color;

		MarkdownState copy() {
			MarkdownState copy = new MarkdownState();
			copy.bold = bold;
			copy.italic = italic;
			copy.underlined = underlined;
			copy.strikethrough = strikethrough;
			copy.obfuscated = obfuscated;
			copy.color = color;
			return copy;
		}
	}
}
