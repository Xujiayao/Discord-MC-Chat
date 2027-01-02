package com.xujiayao.discord_mc_chat.server.discord;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile.Alias;

import java.awt.Color;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Builds a bounded dictionary of unambiguous display aliases and emoji names.
 *
 * @author Xujiayao
 */
final class DisplayDirectory {
	// Retain the lexically first keys independent of cache iteration order. Once evicted, a key
	// cannot re-enter, so a later duplicate cannot accidentally undo an ambiguity decision.
	private static final int MAX_KEYS = 512;
	private final TreeMap<String, Alias> aliases = new TreeMap<>();
	private final TreeSet<String> emojis = new TreeSet<>();

	/** Supply all spellings for one target together. Do not publish game-name -> Discord-name links. */
	void target(Color color, Iterable<String> spellings) {
		String tint = color == null ? "white" : "#%06X".formatted(color.getRGB() & 0xffffff);
		Set<String> seen = new HashSet<>();
		for (String spelling : spellings) {
			if (spelling == null) continue;
			String label = spelling.strip();
			if (label.isEmpty() || label.length() > 100 || label.chars().anyMatch(Character::isISOControl)) continue;
			String key = label.toLowerCase(Locale.ROOT);
			if (key.length() > 100 || !seen.add(key) || key.equals("everyone") || key.equals("here")) continue;
			// Keep ambiguous keys as tombstones, even if a third account has the same name.
			aliases.put(key, aliases.containsKey(key) ? null : new Alias(label, tint));
			if (aliases.size() > MAX_KEYS) aliases.pollLastEntry();
		}
	}

	void emoji(String name) {
		if (name.isBlank() || name.length() > 32) return;
		String key = name.toLowerCase(Locale.ROOT);
		if (key.length() > 32) return;
		emojis.add(key);
		if (emojis.size() > MAX_KEYS) emojis.pollLast();
	}

	LocalRenderProfile build(LocalRenderProfile settings) {
		// Java serialization uses at most three bytes per UTF-16 unit. Reserve extra bytes for
		// object headers, string handles and colors, plus 12 KiB for the enclosing profile.
		Map<String, Alias> names = new HashMap<>();
		Set<String> icons = new HashSet<>();
		if (settings.mentions()) {
			int left = 36 * 1024;
			for (var entry : aliases.entrySet()) {
				Alias alias = entry.getValue();
				if (alias == null) continue;
				int cost = 48 + 3 * (entry.getKey().length() + alias.displayName().length());
				if (cost > left) continue;
				left -= cost;
				names.put(entry.getKey(), alias);
			}
		}
		if (settings.customEmojis()) {
			int left = 12 * 1024;
			for (String icon : emojis) {
				int cost = 8 + 3 * icon.length();
				if (cost > left) continue;
				left -= cost;
				icons.add(icon);
			}
		}
		return new LocalRenderProfile(settings.mask(), settings.language(), settings.zoneId(), settings.linkHover(), names, icons);
	}
}
