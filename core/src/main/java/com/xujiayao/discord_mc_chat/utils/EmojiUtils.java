package com.xujiayao.discord_mc_chat.utils;

import net.fellbaum.jemoji.Emoji;
import net.fellbaum.jemoji.EmojiManager;

import java.util.List;

/**
 * Chooses a stable display alias for a Unicode emoji across supported alias sets.
 *
 * @author Xujiayao
 */
public final class EmojiUtils {

	private EmojiUtils() {
	}

	/**
	 * Returns the preferred Discord-facing alias of an emoji: the first Discord alias, then the first
	 * GitHub/Slack alias, and finally the raw emoji character. Never throws.
	 */
	public static String preferredDiscordAlias(Emoji emoji) {
		List<String> aliases = emoji.getDiscordAliases();
		if (!aliases.isEmpty()) {
			return aliases.getFirst();
		}

		aliases = emoji.getGithubAliases();
		if (!aliases.isEmpty()) {
			return aliases.getFirst();
		}

		aliases = emoji.getSlackAliases();
		if (!aliases.isEmpty()) {
			return aliases.getFirst();
		}

		return emoji.getEmoji();
	}

	/**
	 * Resolves a Unicode string (e.g. a reaction emoji) to its preferred Discord alias. When jemoji does
	 * not know the exact string, the input is returned unchanged.
	 */
	public static String preferredDiscordAlias(String unicode) {
		return EmojiManager.getEmoji(unicode).map(EmojiUtils::preferredDiscordAlias).orElse(unicode);
	}
}
