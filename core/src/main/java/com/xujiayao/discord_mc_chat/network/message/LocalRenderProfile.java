package com.xujiayao.discord_mc_chat.network.message;

import java.io.Serial;
import java.io.Serializable;
import java.time.ZoneId;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Carries display settings and aliases without account IDs or notification permissions.
 *
 * @author Xujiayao
 */
public record LocalRenderProfile(int mask, String language, String zoneId, String linkHover,
								 Map<String, Alias> aliases, Set<String> emojis) implements Serializable {
	@Serial
	private static final long serialVersionUID = 1L;

	public static final int MARKDOWN = 1;
	public static final int UNICODE_EMOJIS = 2;
	public static final int CUSTOM_EMOJIS = 4;
	public static final int MENTIONS = 8;
	public static final int HYPERLINKS = 16;
	public static final int TIMESTAMPS = 32;
	public static final int ALL = 63;

	/** A display name and color shared with game servers. */
	public record Alias(String displayName, String color) implements Serializable {
		@Serial
		private static final long serialVersionUID = 1L;

		public Alias {
			Objects.requireNonNull(displayName);
			Objects.requireNonNull(color);
		}
	}

	public LocalRenderProfile {
		if ((mask & ~ALL) != 0) throw new IllegalArgumentException("Unknown local parsing flags");
		Objects.requireNonNull(language);
		ZoneId.of(zoneId);
		Objects.requireNonNull(linkHover);
		aliases = Map.copyOf(aliases);
		emojis = Set.copyOf(emojis);
	}

	public static LocalRenderProfile plain(int mask) {
		return new LocalRenderProfile(mask, "en_GB", "UTC", "", Map.of(), Set.of());
	}

	public LocalRenderProfile withoutDirectory() {
		return aliases.isEmpty() && emojis.isEmpty() ? this : new LocalRenderProfile(mask, language, zoneId, linkHover, Map.of(), Set.of());
	}

	public boolean enabled() { return mask != 0; }
	public boolean markdown() { return (mask & MARKDOWN) != 0; }
	public boolean unicodeEmojis() { return (mask & UNICODE_EMOJIS) != 0; }
	public boolean customEmojis() { return (mask & CUSTOM_EMOJIS) != 0; }
	public boolean mentions() { return (mask & MENTIONS) != 0; }
	public boolean hyperlinks() { return (mask & HYPERLINKS) != 0; }
	public boolean timestamps() { return (mask & TIMESTAMPS) != 0; }
}
