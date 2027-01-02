package com.xujiayao.discord_mc_chat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Identifies the source revision of a build for diagnostics.
 *
 * @author Xujiayao
 */
public record BuildInfo(String commit, boolean dirty) {
	private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-fA-F]{40}(?:[0-9a-fA-F]{24})?");
	public static final BuildInfo UNKNOWN = new BuildInfo(null, false);

	public BuildInfo {
		// A peer may be older or report arbitrary text. Never print an unvalidated value.
		if (commit == null || !OBJECT_ID.matcher(commit).matches()) {
			commit = "unknown";
			dirty = false;
		} else {
			commit = commit.toLowerCase(Locale.ROOT);
		}
	}

	static BuildInfo load() {
		try (var stream = BuildInfo.class.getResourceAsStream("/dmcc_build.properties")) {
			return read(stream);
		} catch (IOException | IllegalArgumentException e) {
			return UNKNOWN;
		}
	}

	static BuildInfo read(InputStream stream) throws IOException {
		if (stream == null) return UNKNOWN;
		var properties = new Properties();
		properties.load(stream);
		String dirty = properties.getProperty("git.dirty");
		if (!"true".equals(dirty) && !"false".equals(dirty)) return UNKNOWN;
		return new BuildInfo(properties.getProperty("git.commit"), Boolean.parseBoolean(dirty));
	}

	public String shortCommit() {
		return commit.substring(0, Math.min(8, commit.length()));
	}

	public String label() {
		return shortCommit() + (dirty ? "-dirty" : "");
	}

	public boolean differsFrom(BuildInfo other) {
		return !equals(UNKNOWN) && !other.equals(UNKNOWN) && !equals(other);
	}
}
