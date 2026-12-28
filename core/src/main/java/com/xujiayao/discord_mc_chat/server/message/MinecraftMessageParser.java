package com.xujiayao.discord_mc_chat.server.message;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import com.xujiayao.discord_mc_chat.server.discord.DiscordManager;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager;
import com.xujiayao.discord_mc_chat.server.message.MessageParserCommon.MarkdownState;
import com.xujiayao.discord_mc_chat.server.message.MessageParserCommon.Timing;
import com.xujiayao.discord_mc_chat.utils.TextSegmentUtils;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.emoji.RichCustomEmoji;
import net.fellbaum.jemoji.EmojiManager;
import tools.jackson.databind.JsonNode;

import java.awt.Color;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses plain-text messages originating from Minecraft into Discord-ready message strings and
 * Minecraft-ready rich segments.
 *
 * @author Xujiayao
 */
public final class MinecraftMessageParser {

	private static final Pattern NOTIFICATION_WORD = Pattern.compile("@[A-Za-z0-9_]{1,32}+");
	private static final Pattern DISCORD_ALIAS_EMOJI_PATTERN = Pattern.compile("(?<![A-Za-z0-9_]):([A-Za-z0-9_+\\-]+):(?![A-Za-z0-9_])");

	private static final Pattern MESSAGE_PLACEHOLDER_PATTERN = Pattern.compile("\\{message}");

	private static final List<String> MARKDOWN_DELIMITERS = List.of("***", "~~", "||", "**", "__", "*", "_");
	private static final String QUOTE_COLOR = "gray";

	private MinecraftMessageParser() {
	}

	/**
	 * Custom messages are not loaded in {@code multi_server_client} mode, and stay unset when the
	 * custom_messages file fails to load, so every template lookup must tolerate a null root.
	 *
	 * @return The template node at the given path, or null when custom messages are unavailable.
	 */
	private static JsonNode customMessageNode(String... path) {
		JsonNode node = I18nManager.getCustomMessages();
		if (node == null) {
			return null;
		}
		for (String part : path) {
			node = node.path(part);
		}
		return node;
	}

	public static ParsedMessage parseUserMessage(String raw, boolean parseForMinecraft) {
		return parsePublicChat(raw, true, parseForMinecraft, false);
	}

	public static ParsedMessage parseSystemMessage(String raw, boolean parseForMinecraft) {
		return parsePublicChat(raw, true, parseForMinecraft, false);
	}

	public static ParsedMessage parseCommandMessage(String command) {
		String discordContent = "`" + command + "`";
		List<TextSegment> mc = List.of(new TextSegment(command));
		return new ParsedMessage(discordContent, mc, Set.of(), false);
	}

	public static String getMentionNotificationText(String senderDisplayName) {
		JsonNode mentionedNode = customMessageNode("xxxxx_to_minecraft", "mentioned");
		String template = mentionedNode == null ? "{effective_name} mentioned you!" : mentionedNode.asString("{effective_name} mentioned you!");
		return template.replace("{effective_name}", senderDisplayName);
	}

	public static List<TextSegment> buildUserMessageSegments(String serverName,
	                                                         String effectiveName,
	                                                         String roleColor,
	                                                         List<TextSegment> parsedMessageSegments) {
		return buildTemplateSegments(
				customMessageNode("xxxxx_to_minecraft", "user_message"),
				serverName,
				effectiveName,
				roleColor,
				parsedMessageSegments
		);
	}

	public static List<TextSegment> buildSystemMessageSegments(String serverName, List<TextSegment> parsedMessageSegments) {
		return buildTemplateSegments(
				customMessageNode("xxxxx_to_minecraft", "system_message"),
				serverName,
				"",
				"white",
				parsedMessageSegments
		);
	}

	public static List<TextSegment> buildEchoUserMessageSegments(String serverName,
	                                                             String effectiveName,
	                                                             String roleColor,
	                                                             List<TextSegment> parsedMessageSegments) {
		String mode = ConfigManager.getString("mode", "single_server");
		return buildTemplateSegments(
				customMessageNode("echo_to_source", mode, "user_message"),
				serverName,
				effectiveName,
				roleColor,
				parsedMessageSegments
		);
	}

	public static List<TextSegment> buildEchoSystemMessageSegments(String serverName, List<TextSegment> parsedMessageSegments) {
		String mode = ConfigManager.getString("mode", "single_server");
		return buildTemplateSegments(
				customMessageNode("echo_to_source", mode, "system_message"),
				serverName,
				"",
				"white",
				parsedMessageSegments
		);
	}

	/**
	 * Render an already-authorized body. A notification request does not imply either a Discord
	 * destination or permission to recolor the relay. The caller gates each recipient separately.
	 */
	public static ParsedMessage parsePublicChat(String raw, boolean discord, boolean relay, boolean notifySource) {
		String source = raw == null ? "" : raw;
		if (!discord && !relay && !notifySource) {
			return new ParsedMessage(source, List.of(new TextSegment(source)), Set.of(), false);
		}
		// The mention and emoji tables are built lazily on first actual use, so a message without any
		// '@' or ':alias:' never walks linked accounts, members, roles or emojis.
		MentionContext context = new MentionContext();

		boolean parseDiscordMentions = discord && ConfigManager.getBoolean("message_parsing.minecraft_to_discord.mentions", false);
		boolean parseDiscordCustomEmojis = discord && ConfigManager.getBoolean("message_parsing.minecraft_to_discord.custom_emojis", false);
		List<ChatLinks.Span> links = ChatLinks.scan(source);
		String discordContent = parseForDiscord(source, links, context, parseDiscordMentions, parseDiscordCustomEmojis);

		boolean mentions = relay && ConfigManager.getBoolean("message_parsing.minecraft_relay.mentions", false);
		if (notifySource || mentions) {
			// Never run this scan on the display segments: they may contain injected names and labels.
			int cursor = 0;
			for (var link : links) {
				context.collectTargets(source.substring(cursor, link.start()));
				cursor = link.end();
			}
			context.collectTargets(source.substring(cursor));
		}
		List<TextSegment> segments = relay ? parseForMinecraft(source, links, context, new BodyOptions(
				mentions, ConfigManager.getBoolean("message_parsing.minecraft_relay.custom_emojis", false),
				ConfigManager.getBoolean("message_parsing.minecraft_relay.unicode_emojis", false),
				ConfigManager.getBoolean("message_parsing.minecraft_relay.markdown", false),
				ConfigManager.getBoolean("message_parsing.minecraft_relay.hyperlinks", false),
				ConfigManager.getBoolean("message_parsing.minecraft_relay.timestamps", false) ? Timing.server() : null,
				I18nManager.getDmccTranslation("discord.message_parser.click_to_open_link"))) : List.of(new TextSegment(source));

		return new ParsedMessage(discordContent, segments, Set.copyOf(context.mentionedPlayerUuids), context.mentionEveryone);
	}

	/** Resolve each source-only request token as one complete alias. Never reparse it as chat. */
	public static ParsedMessage parseNotificationTokens(List<String> tokens) {
		MentionContext context = new MentionContext();
		if (tokens != null && tokens.size() <= 32) {
			for (String token : tokens) {
				if (token == null || token.length() < 2 || token.length() > 101 || token.charAt(0) != '@'
						|| token.indexOf('@', 1) >= 0 || token.chars().anyMatch(Character::isISOControl)
						|| !ChatLinks.scan(token).isEmpty()) continue;
				String alias = token.substring(1).toLowerCase(Locale.ROOT);
				if (alias.equals("here") || alias.equals("everyone")) {
					context.mentionEveryone = true;
				} else {
					context.ensureMentionTables();
					MentionTarget target = context.allMentionByAlias.get(alias);
					if (target != null) context.collect(target);
				}
			}
		}
		return new ParsedMessage("", List.of(), Set.copyOf(context.mentionedPlayerUuids), context.mentionEveryone);
	}

	private static String parseForDiscord(String raw,
	                                      List<ChatLinks.Span> links,
	                                      MentionContext context,
	                                      boolean parseMentions,
	                                      boolean parseCustomEmojis) {
		if ((!parseMentions && !parseCustomEmojis) || raw.isEmpty()) {
			return raw;
		}

		if (links.isEmpty()) return discordText(raw, context, parseMentions, parseCustomEmojis);
		StringBuilder result = new StringBuilder(raw.length());
		int pos = 0;
		for (ChatLinks.Span link : links) {
			result.append(discordText(raw.substring(pos, link.start()), context, parseMentions, parseCustomEmojis));
			result.append(raw, link.start(), link.end());
			pos = link.end();
		}
		return result.append(discordText(raw.substring(pos), context, parseMentions, parseCustomEmojis)).toString();
	}

	private static String discordText(String raw, MentionContext context, boolean parseMentions, boolean parseCustomEmojis) {
		String out = parseMentions ? convertMentionsForDiscord(raw, context) : raw;
		if (!parseCustomEmojis) {
			return out;
		}
		Matcher emojiMatcher = DISCORD_ALIAS_EMOJI_PATTERN.matcher(out);
		StringBuilder rebuilt = new StringBuilder(out.length() + 32);
		int cursor = 0;
		while (emojiMatcher.find()) {
			rebuilt.append(out, cursor, emojiMatcher.start());
			String emojiAlias = emojiMatcher.group(1);
			RichCustomEmoji emoji = context.customEmojiNames().get(emojiAlias.toLowerCase(Locale.ROOT));
			if (emoji != null) {
				rebuilt.append(emoji.isAnimated() ? "<a:" : "<:")
						.append(emoji.getName())
						.append(":")
						.append(emoji.getId())
						.append(">");
			} else {
				rebuilt.append(emojiMatcher.group());
			}
			cursor = emojiMatcher.end();
		}
		rebuilt.append(out.substring(cursor));
		return rebuilt.toString();
	}

	/**
	 * Minimal input for a source-only notification lookup. Never send the containing sentence or
	 * synthesize an alias from adjacent words. The hub still resolves each token independently.
	 * This does not depend on whether the sender enabled visual mention highlighting.
	 */
	public static List<String> notificationTokens(String raw, LocalRenderProfile profile) {
		if (raw == null || raw.length() > 4096 || raw.indexOf('@') < 0) return List.of();
		LocalDirectory directory = new LocalDirectory(profile);
		Map<String, String> tokens = new LinkedHashMap<>();
		int cursor = 0;
		for (var link : ChatLinks.scan(raw)) {
			collectTokens(raw.substring(cursor, link.start()), directory, tokens);
			cursor = link.end();
		}
		collectTokens(raw.substring(cursor), directory, tokens);
		return List.copyOf(tokens.values());
	}

	private static void collectTokens(String text, LocalDirectory directory, Map<String, String> tokens) {
		Matcher word = NOTIFICATION_WORD.matcher(text);
		for (int i = 0; i < text.length() && tokens.size() < 32; i++) {
			if (!notificationStart(text, i)) continue;
			MentionMatch known = directory.match(text, i + 1);
			int end;
			if (known != null) {
				end = known.endExclusive;
			} else if (word.region(i, text.length()).lookingAt()) {
				end = word.end();
			} else {
				continue;
			}
			if (end < text.length() && (isWordChar(text.charAt(end)) || text.charAt(end) == '@')) continue;
			String token = text.substring(i, end);
			if (token.indexOf('@', 1) < 0 && token.chars().noneMatch(Character::isISOControl)) {
				tokens.putIfAbsent(token.toLowerCase(Locale.ROOT), token);
			}
			i = end - 1;
		}
	}

	/** Render a display copy using just the supplied snapshot, without lookups or notification grants. */
	public static List<TextSegment> parseLocal(String raw, LocalRenderProfile profile) {
		return parseLocal(raw, profile, Instant.now().getEpochSecond());
	}

	public static List<TextSegment> parseLocal(String raw, LocalRenderProfile profile, long nowEpochSecond) {
		String source = raw == null ? "" : raw;
		if (!profile.enabled() || source.isEmpty()) return List.of(new TextSegment(source));
		Timing timing = profile.timestamps() ? new Timing(Locale.forLanguageTag(profile.language().replace('_', '-')),
				ZoneId.of(profile.zoneId()), nowEpochSecond, true) : null;
		BodyOptions options = new BodyOptions(profile.mentions(), profile.customEmojis(), profile.unicodeEmojis(),
				profile.markdown(), profile.hyperlinks(), timing, profile.linkHover());
		return parseForMinecraft(source, ChatLinks.scan(source), new LocalDirectory(profile), options);
	}

	private record BodyOptions(boolean mentions, boolean customEmojis, boolean unicodeEmojis, boolean markdown,
	                           boolean hyperlinks, Timing timing, String linkHover) {
	}

	private static List<TextSegment> parseForMinecraft(String raw, List<ChatLinks.Span> links,
	                                                   BodyDirectory context, BodyOptions options) {
		// The address and its label are opaque even when automatic links are disabled. Keep this
		// metadata out of TextSegment: it is only relevant during this parse, not part of the wire format.
		Map<TextSegment, ChatLinks.Span> protectedSpans = new IdentityHashMap<>();
		List<TextSegment> out = new ArrayList<>();
		for (TextSegment segment : parseMarkdownSegments(raw, links, protectedSpans, options.markdown())) {
			ChatLinks.Span link = protectedSpans.get(segment);
			if (link != null) {
				out.add(!options.hyperlinks() || link.target() == null ? segment : MessageParserCommon.buildLinkSegment(
						segment, link.label(), link.target(), options.linkHover()));
				continue;
			}
			List<TextSegment> segments = options.mentions() ? splitSegmentByMention(segment, context) : List.of(segment);
			if (options.timing() != null) segments = MessageParserCommon.splitSegmentsByTimestamp(segments, options.timing());
			if (options.customEmojis()) segments = splitSegmentsByCustomEmoji(segments, context);
			if (options.unicodeEmojis()) segments = MessageParserCommon.splitSegmentsByUnicodeEmoji(segments);
			out.addAll(segments);
		}
		return out;
	}

	/**
	 * Called on the first candidate only. Never fetch a missing user, member or Minecraft name in the
	 * chat path. A cold cache can still address a stored player name, but never substitutes a raw ID.
	 */
	private static void buildMentionTables(MentionContext context) {
		Map<String, MentionTarget> allMentionByAlias = new HashMap<>();

		List<Member> allMembers = DiscordManager.getAllMembers();
		Map<String, Member> membersById = new HashMap<>();
		for (Member member : allMembers) {
			membersById.put(member.getId(), member);
		}

		// getAllLinks is a live view. Its ArrayLists are mutated under the manager's class monitor.
		// Keep the lock only for the snapshot, never while consulting JDA or constructing aliases.
		Map<String, List<LinkedAccountManager.LinkEntry>> allLinks = new HashMap<>();
		synchronized (LinkedAccountManager.class) {
			LinkedAccountManager.getAllLinks().forEach((id, links) -> allLinks.put(id, List.copyOf(links)));
		}
		for (Map.Entry<String, List<LinkedAccountManager.LinkEntry>> entry : allLinks.entrySet()) {
			String discordId = entry.getKey();
			List<String> linkedUuids = entry.getValue().stream().map(LinkedAccountManager.LinkEntry::minecraftUuid).toList();
			context.linkedByDiscordId.put(discordId, linkedUuids);

			Member member = membersById.get(discordId);
			String roleColor = DiscordMessageParser.getRoleColorHex(member);
			for (LinkedAccountManager.LinkEntry link : entry.getValue()) {
				String playerName = link.playerName();
				if (playerName != null && !playerName.isBlank()) {
					String displayName = member == null ? playerName : member.getEffectiveName();
					putMentionAlias(allMentionByAlias, playerName,
							new MentionTarget(MentionType.USER, discordId, displayName, roleColor, linkedUuids));
				}
			}
		}

		for (Member member : allMembers) {
			String discordId = member.getId();
			MentionTarget target = new MentionTarget(
					MentionType.USER,
					discordId,
					member.getEffectiveName(),
					DiscordMessageParser.getRoleColorHex(member),
					context.linkedByDiscordId.getOrDefault(discordId, List.of())
			);

			User user = member.getUser();
			putMentionAlias(allMentionByAlias, user.getName(), target);
			putMentionAlias(allMentionByAlias, member.getEffectiveName(), target);
		}

		for (Role role : DiscordManager.getAllRoles()) {
			String color = "white";
			Color roleColor = role.getColors().getPrimary();
			if (roleColor != null) {
				color = "#%06X".formatted(roleColor.getRGB() & 0xFFFFFF);
			}
			MentionTarget roleTarget = new MentionTarget(MentionType.ROLE, role.getId(), role.getName(), color, List.of());
			putMentionAlias(allMentionByAlias, role.getName(), roleTarget);
		}

		MentionTarget everyone = new MentionTarget(MentionType.EVERYONE_HERE, "everyone", "everyone", "yellow", List.of());
		MentionTarget here = new MentionTarget(MentionType.EVERYONE_HERE, "here", "here", "yellow", List.of());
		allMentionByAlias.put("everyone", everyone);
		allMentionByAlias.put("here", here);

		// Longest alias first, as before, additionally bucketed by first character to avoid scanning all aliases.
		List<String> aliasesByLengthDesc = new ArrayList<>(allMentionByAlias.keySet());
		aliasesByLengthDesc.sort(Comparator.comparingInt(String::length).reversed());

		Map<Character, List<String>> aliasesByFirstChar = new HashMap<>();
		for (String alias : aliasesByLengthDesc) {
			aliasesByFirstChar.computeIfAbsent(Character.toUpperCase(alias.charAt(0)), firstChar -> new ArrayList<>()).add(alias);
		}

		context.allMentionByAlias = allMentionByAlias;
		context.mentionAliasesByFirstChar = aliasesByFirstChar;
	}

	private static List<TextSegment> parseMarkdownSegments(String raw, List<ChatLinks.Span> links,
	                                                     Map<TextSegment, ChatLinks.Span> protectedSpans, boolean markdown) {
		if (raw.isEmpty()) {
			return List.of(new TextSegment(""));
		}

		List<TextSegment> out = new ArrayList<>();
		MarkdownState state = new MarkdownState();
		int start = 0;
		int nextLink = 0;
		while (start < raw.length()) {
			int newline = raw.indexOf('\n', start);
			int lineEnd = newline >= 0 ? newline : raw.length();
			String line = raw.substring(start, lineEnd);

			int firstLink = nextLink;
			while (nextLink < links.size() && links.get(nextLink).start() < lineEnd) nextLink++;
			List<TextSegment> lineSegments = parseMarkdownLine(line, state, start, links.subList(firstLink, nextLink), protectedSpans, markdown);
			out.addAll(markdown ? applyLineMarkdownDecorations(line, lineSegments) : lineSegments);

			if (newline < 0) {
				break;
			}
			out.add(new TextSegment("\n"));
			start = newline + 1;
		}
		return out;
	}

	private static List<TextSegment> parseMarkdownLine(String raw, MarkdownState state, int offset,
	                                                List<ChatLinks.Span> links, Map<TextSegment, ChatLinks.Span> protectedSpans,
	                                                boolean markdown) {
		if (!markdown && links.isEmpty()) return List.of(new TextSegment(raw));
		List<TextSegment> out = new ArrayList<>();
		StringBuilder plain = new StringBuilder();
		// Look for closing delimiters across whole links, never *inside* their destinations.
		String syntax = raw;
		if (markdown && (!links.isEmpty() || raw.indexOf('_') >= 0)) {
			char[] masked = raw.toCharArray();
			for (var link : links) Arrays.fill(masked, link.start() - offset, link.end() - offset, ' ');
			Matcher aliases = DISCORD_ALIAS_EMOJI_PATTERN.matcher(raw);
			while (aliases.find()) Arrays.fill(masked, aliases.start(), aliases.end(), ' ');
			syntax = new String(masked);
		}
		ClosingDelimiterLookup closingDelimiters = new ClosingDelimiterLookup(syntax);

		int i = 0;
		int next = 0;
		while (i < raw.length()) {
			if (next < links.size() && links.get(next).start() == offset + i) {
				appendStyled(out, plain, state);
				ChatLinks.Span link = links.get(next++);
				plain.append(raw, i, link.end() - offset);
				appendStyled(out, plain, state);
				protectedSpans.put(out.getLast(), link);
				i = link.end() - offset;
				continue;
			}
			if (!markdown) {
				plain.append(raw.charAt(i++));
				continue;
			}
			boolean matched = false;
			for (String delimiter : MARKDOWN_DELIMITERS) {
				if (!syntax.startsWith(delimiter, i)) {
					continue;
				}
				if (!shouldConsumeDelimiter(state, delimiter, i, closingDelimiters)) {
					continue;
				}
				appendStyled(out, plain, state);
				toggleMarkdownState(state, delimiter);
				i += delimiter.length();
				matched = true;
				break;
			}
			if (!matched) {
				plain.append(raw.charAt(i));
				i++;
			}
		}

		appendStyled(out, plain, state);
		return out;
	}

	private static List<TextSegment> applyLineMarkdownDecorations(String line, List<TextSegment> lineSegments) {
		if (lineSegments.isEmpty()) {
			return lineSegments;
		}

		boolean quote = false;
		boolean heading = false;

		if (MessageParserCommon.isMarkdownQuoteLine(line)) {
			quote = true;
		}
		if (MessageParserCommon.isMarkdownHeadingLine(line)) {
			heading = true;
		}

		if (!quote && !heading) {
			return lineSegments;
		}

		if (quote) {
			for (TextSegment segment : lineSegments) {
				segment.color = QUOTE_COLOR;
			}
		}
		if (heading) {
			for (TextSegment segment : lineSegments) {
				segment.bold = true;
			}
		}
		return lineSegments;
	}

	private static List<TextSegment> splitSegmentByMention(TextSegment segment, BodyDirectory context) {
		List<TextSegment> out = new ArrayList<>();
		String text = segment.text;
		int cursor = 0;
		int i = 0;
		while (i < text.length()) {
			if (text.charAt(i) == '@' && isMentionStartBoundary(text, i)) {
				MentionMatch match = context.match(text, i + 1);
				if (match != null) {
					if (i > cursor) {
						out.add(TextSegmentUtils.copySegment(segment, text.substring(cursor, i)));
					}
					TextSegment mention = TextSegmentUtils.copySegment(segment, "[@" + match.target.displayName + "]");
					mention.color = match.target.color;
					out.add(mention);

					i = match.endExclusive;
					cursor = i;
					continue;
				}
			}
			i++;
		}
		if (cursor == 0) {
			out.add(segment);
		} else if (cursor < text.length()) {
			out.add(TextSegmentUtils.copySegment(segment, text.substring(cursor)));
		}
		return out;
	}

	private static List<TextSegment> splitSegmentsByCustomEmoji(List<TextSegment> segments, BodyDirectory context) {
		return MessageParserCommon.splitSegments(segments, DISCORD_ALIAS_EMOJI_PATTERN, (segment, matcher) -> {
			String aliasName = matcher.group(1).toLowerCase(Locale.ROOT);
			// Same order as before: the custom emoji table first, the jemoji lookup only as fallback.
			if (!context.hasEmoji(aliasName, matcher.group())) {
				return null;
			}
			TextSegment emoji = TextSegmentUtils.copySegment(segment, matcher.group());
			emoji.color = "yellow";
			return emoji;
		});
	}

	private static void toggleMarkdownState(MarkdownState state, String delimiter) {
		switch (delimiter) {
			case "***" -> {
				state.bold = !state.bold;
				state.italic = !state.italic;
			}
			case "**" -> state.bold = !state.bold;
			case "*", "_" -> state.italic = !state.italic;
			case "__" -> state.underlined = !state.underlined;
			case "~~" -> state.strikethrough = !state.strikethrough;
			case "||" -> state.obfuscated = !state.obfuscated;
			default -> {
			}
		}
	}

	private static boolean shouldConsumeDelimiter(MarkdownState state, String delimiter, int at, ClosingDelimiterLookup closingDelimiters) {
		if (isDelimiterActive(state, delimiter)) {
			return true;
		}
		return closingDelimiters.hasClosingDelimiter(at + delimiter.length(), delimiter);
	}

	/**
	 * Answers "does a closing delimiter follow?" in O(1) after one lazy O(n) scan per delimiter instead
	 * of rescanning from every occurrence. The escape-aware walk is unchanged (a backslash skips the next
	 * character, otherwise advance by one, stopping past the last fitting position); reachable[i] is the
	 * first delimiter occurrence reachable from i, or -1.
	 */
	private static final class ClosingDelimiterLookup {
		private final String text;
		private final Map<String, int[]> reachableByDelimiter = new HashMap<>();

		private ClosingDelimiterLookup(String text) {
			this.text = text;
		}

		private boolean hasClosingDelimiter(int start, String delimiter) {
			int limit = text.length() - delimiter.length();
			if (start > limit) {
				return false;
			}
			return reachableByDelimiter.computeIfAbsent(delimiter, this::scan)[start] >= 0;
		}

		private int[] scan(String delimiter) {
			int limit = text.length() - delimiter.length();
			int[] reachable = new int[limit + 1];
			for (int i = limit; i >= 0; i--) {
				if (text.charAt(i) == '\\') {
					int next = i + 2;
					reachable[i] = next <= limit ? reachable[next] : -1;
				} else if (text.startsWith(delimiter, i)) {
					reachable[i] = i;
				} else {
					reachable[i] = i + 1 <= limit ? reachable[i + 1] : -1;
				}
			}
			return reachable;
		}
	}

	private static boolean isDelimiterActive(MarkdownState state, String delimiter) {
		return switch (delimiter) {
			case "***" -> state.bold && state.italic;
			case "**" -> state.bold;
			case "*", "_" -> state.italic;
			case "__" -> state.underlined;
			case "~~" -> state.strikethrough;
			case "||" -> state.obfuscated;
			default -> false;
		};
	}

	private static void appendStyled(List<TextSegment> segments, StringBuilder plain, MarkdownState state) {
		if (plain.isEmpty()) {
			return;
		}
		TextSegment segment = new TextSegment(plain.toString());
		segment.bold = state.bold;
		segment.italic = state.italic;
		segment.underlined = state.underlined;
		segment.strikethrough = state.strikethrough;
		segment.obfuscated = state.obfuscated;
		if (segment.obfuscated) {
			segment.hoverText = segment.text;
		}
		segments.add(segment);
		plain.setLength(0);
	}

	private static List<TextSegment> buildTemplateSegments(JsonNode templateNode,
	                                                       String serverName,
	                                                       String effectiveName,
	                                                       String roleColor,
	                                                       List<TextSegment> parsedMessageSegments) {
		List<TextSegment> out = new ArrayList<>();
		if (templateNode == null || !templateNode.isArray()) {
			return out;
		}
		for (JsonNode segNode : templateNode) {
			String text = segNode.path("text").asString("");
			boolean bold = segNode.path("bold").asBoolean(false);
			String color = segNode.path("color").asString("");

			text = replaceTemplatePlaceholders(text, serverName, effectiveName, roleColor);
			color = replaceTemplatePlaceholders(color, serverName, effectiveName, roleColor);

			if (!text.contains("{message}")) {
				out.add(new TextSegment(text, bold, color));
				continue;
			}

			String[] parts = MESSAGE_PLACEHOLDER_PATTERN.split(text, -1);
			if (!parts[0].isEmpty()) {
				out.add(new TextSegment(parts[0], bold, color));
			}

			List<TextSegment> contentSegments = TextSegmentUtils.copySegments(parsedMessageSegments);
			TextSegmentUtils.applyDefaultColor(contentSegments, color);
			out.addAll(contentSegments);

			if (parts.length > 1 && !parts[1].isEmpty()) {
				out.add(new TextSegment(parts[1], bold, color));
			}
		}
		return out;
	}

	private static String replaceTemplatePlaceholders(String text, String serverName, String effectiveName, String roleColor) {
		return text.replace("{server}", serverName)
				.replace("{server_color}", getServerColor(serverName))
				.replace("{effective_name}", effectiveName)
				.replace("{display_name}", effectiveName)
				.replace("{role_color}", roleColor);
	}

	private static String getServerColor(String serverName) {
		if (!"standalone".equals(ConfigManager.getString("mode", ""))) {
			return "white";
		}
		JsonNode servers = ConfigManager.getConfigNode("multi_server.servers");
		if (servers.isArray()) {
			for (JsonNode node : servers) {
				if (serverName.equals(node.path("name").asString())) {
					String color = node.path("color").asString("white");
					return color == null || color.isBlank() ? "white" : color;
				}
			}
		}
		return "white";
	}

	private static void putMentionAlias(Map<String, MentionTarget> allMap,
	                                    String alias,
	                                    MentionTarget target) {
		if (alias == null) {
			return;
		}
		String normalized = alias.trim().toLowerCase(Locale.ROOT);
		if (normalized.isEmpty()) {
			return;
		}
		allMap.putIfAbsent(normalized, target);
	}

	private static String convertMentionsForDiscord(String raw, MentionContext context) {
		StringBuilder out = new StringBuilder(raw.length() + 16);
		int cursor = 0;
		int i = 0;
		while (i < raw.length()) {
			if (raw.charAt(i) == '@' && isMentionStartBoundary(raw, i)) {
				MentionMatch match = findMentionMatch(raw, i + 1, context);
				if (match != null) {
					out.append(raw, cursor, i);
					switch (match.target.type) {
						case USER -> out.append("<@").append(match.target.id).append(">");
						case ROLE -> out.append("<@&").append(match.target.id).append(">");
						case EVERYONE_HERE -> out.append("@").append(match.target.displayName);
					}
					i = match.endExclusive;
					cursor = i;
					continue;
				}
			}
			i++;
		}
		out.append(raw.substring(cursor));
		return out.toString();
	}

	private static MentionMatch findMentionMatch(String text, int contentStart, MentionContext context) {
		context.ensureMentionTables();

		// Bucket lookup instead of a scan over every alias: regionMatches(ignoreCase) compares the
		// first character with Character.toUpperCase, so only aliases in that bucket can match, and
		// the bucket keeps the original longest-alias-first order.
		List<String> candidates = contentStart < text.length()
				? context.mentionAliasesByFirstChar.get(Character.toUpperCase(text.charAt(contentStart)))
				: null;
		if (candidates != null) {
			for (String alias : candidates) {
				int end = contentStart + alias.length();
				if (end > text.length()) {
					continue;
				}
				if (!text.regionMatches(true, contentStart, alias, 0, alias.length())) {
					continue;
				}
				if (end < text.length() && isWordChar(text.charAt(end))) {
					continue;
				}
				MentionTarget target = context.allMentionByAlias.get(alias);
				if (target != null) {
					return new MentionMatch(target, end);
				}
			}
		}

		// Do not retry with ASCII-only boundaries: '@everyone中' is not a group mention.
		return null;
	}

	private static boolean notificationStart(String text, int i) {
		return text.charAt(i) == '@' && isMentionStartBoundary(text, i)
				&& (i == 0 || "@<\\/".indexOf(text.charAt(i - 1)) < 0);
	}

	private static boolean isMentionStartBoundary(String text, int atIndex) {
		return atIndex == 0 || !isWordChar(text.charAt(atIndex - 1));
	}

	private static boolean isWordChar(char ch) {
		return Character.isLetterOrDigit(ch) || ch == '_';
	}

	private enum MentionType {
		USER,
		ROLE,
		EVERYONE_HERE
	}

	/**
	 * Parsed message for both the Discord and the Minecraft output.
	 */
	public record ParsedMessage(
			String discordContent,
			List<TextSegment> minecraftSegments,
			Set<String> mentionedPlayerUuids,
			boolean mentionEveryone
	) {
	}

	private record MentionTarget(MentionType type, String id, String displayName, String color,
	                             List<String> linkedMinecraftUuids) {
	}

	private record MentionMatch(MentionTarget target, int endExclusive) {
	}

	private interface BodyDirectory {
		MentionMatch match(String text, int start);

		boolean hasEmoji(String name, String alias);
	}

	private record LocalDirectory(LocalRenderProfile profile) implements BodyDirectory {
		@Override
		public MentionMatch match(String text, int start) {
			// The snapshot caps aliases at 100 UTF-16 code units. Look up possible word boundaries
			// longest-first, rather than scanning/sorting the entire directory on the server thread.
			for (int end = start + Math.min(text.length() - start, 100); end > start; end--) {
				if (end < text.length() && isWordChar(text.charAt(end))) continue;
				String key = text.substring(start, end).toLowerCase(Locale.ROOT);
				if (key.equals("everyone") || key.equals("here")) {
					return new MentionMatch(new MentionTarget(MentionType.EVERYONE_HERE, "", key, "yellow", List.of()), end);
				}
				var alias = profile.aliases().get(key);
				if (alias != null) {
					return new MentionMatch(new MentionTarget(MentionType.USER, "", alias.displayName(), alias.color(), List.of()), end);
				}
			}
			return null;
		}

		@Override
		public boolean hasEmoji(String name, String alias) {
			return profile.emojis().contains(name) || !EmojiManager.getByDiscordAlias(alias).isEmpty();
		}
	}

	private static final class MentionContext implements BodyDirectory {
		private final Set<String> mentionedPlayerUuids = new HashSet<>();
		private final Map<String, List<String>> linkedByDiscordId = new HashMap<>();
		private final Set<String> expandedRoles = new HashSet<>();
		private boolean mentionEveryone;

		// Lazily filled, valid only until the end of this parse; never cached across messages because
		// account link/unlink or Discord-side member/role/emoji changes have no invalidation hook here.
		private Map<String, MentionTarget> allMentionByAlias;
		private Map<Character, List<String>> mentionAliasesByFirstChar;
		private Map<String, RichCustomEmoji> customEmojiByName;

		// Per-context cache; remembering an answer cannot go stale because the jemoji table is static at runtime.
		private final Map<String, Boolean> jemojiAliasQueries = new HashMap<>();

		private void ensureMentionTables() {
			if (allMentionByAlias == null) {
				buildMentionTables(this);
			}
		}

		private Map<String, RichCustomEmoji> customEmojiNames() {
			if (customEmojiByName == null) {
				Map<String, RichCustomEmoji> emojisByName = new HashMap<>();
				for (RichCustomEmoji emoji : DiscordManager.getAllCustomEmojis()) {
					emojisByName.putIfAbsent(emoji.getName().toLowerCase(Locale.ROOT), emoji);
				}
				customEmojiByName = emojisByName;
			}
			return customEmojiByName;
		}

		@Override
		public boolean hasEmoji(String name, String discordAlias) {
			return customEmojiNames().containsKey(name)
					|| jemojiAliasQueries.computeIfAbsent(discordAlias, alias -> !EmojiManager.getByDiscordAlias(alias).isEmpty());
		}

		@Override
		public MentionMatch match(String text, int start) {
			return findMentionMatch(text, start, this);
		}

		private void collect(MentionTarget target) {
			mentionedPlayerUuids.addAll(target.linkedMinecraftUuids);
			if (target.type == MentionType.EVERYONE_HERE) mentionEveryone = true;
			// Most messages mention no roles. Expand only referenced roles and reuse the same link snapshot.
			if (target.type == MentionType.ROLE && expandedRoles.add(target.id)) {
				for (String id : DiscordManager.getDiscordIdsByRoleId(target.id)) {
					mentionedPlayerUuids.addAll(linkedByDiscordId.getOrDefault(id, List.of()));
				}
			}
		}

		void collectTargets(String text) {
			for (int i = 0; i < text.length(); i++) {
				if (!notificationStart(text, i)) continue;
				var found = match(text, i + 1);
				if (found == null || (found.endExclusive < text.length() && text.charAt(found.endExclusive) == '@')) continue;
				collect(found.target);
				i = found.endExclusive - 1;
			}
		}
	}
}
