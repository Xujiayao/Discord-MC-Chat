package com.xujiayao.discord_mc_chat.utils;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static com.xujiayao.discord_mc_chat.Constants.JSON_MAPPER;
import static com.xujiayao.discord_mc_chat.Constants.YAML_MAPPER;

/**
 * JSON utility class that wraps Jackson operations.
 * <p>
 * Uses the YAML_MAPPER from Constants for JSON processing to support # comments in JSON (BlazeAndCaves).
 * Translation-resource input is normalized before parsing to tolerate legacy translation resources.
 *
 * @author Xujiayao
 */
public final class JsonUtils {

	private JsonUtils() {
	}

	/** The YAML reader also accepts translation packs containing hash comments. */
	public static Map<String, String> toStringMap(String json) {
		return YAML_MAPPER.readValue(normalize(json), new TypeReference<Map<String, String>>() {
		});
	}

	public static Map<String, String> toStringMap(Reader reader) throws IOException {
		StringWriter writer = new StringWriter();
		reader.transferTo(writer);
		return YAML_MAPPER.readValue(normalize(writer.toString()), new TypeReference<Map<String, String>>() {
		});
	}

	public static Map<String, String> toStringMap(InputStream inputStream) throws IOException {
		return YAML_MAPPER.readValue(normalize(new String(inputStream.readAllBytes(), StandardCharsets.UTF_8)), new TypeReference<Map<String, String>>() {
		});
	}

	/** Removes comments outside string literals and expands indentation tabs for legacy translation packs. */
	private static String normalize(String input) {
		StringBuilder normalized = new StringBuilder(input.length());
		boolean inString = false;
		boolean escaping = false;
		boolean inLineComment = false;
		boolean inBlockComment = false;
		boolean lineStart = true;

		for (int i = 0; i < input.length(); i++) {
			char ch = input.charAt(i);
			char next = i + 1 < input.length() ? input.charAt(i + 1) : '\0';

			if (inLineComment) {
				if (ch == '\r' || ch == '\n') {
					inLineComment = false;
					normalized.append(ch);
					lineStart = true;
				}
				continue;
			}

			if (inBlockComment) {
				if (ch == '*' && next == '/') {
					inBlockComment = false;
					i++;
					continue;
				}

				if (ch == '\r' || ch == '\n') {
					normalized.append(ch);
					lineStart = true;
				}
				continue;
			}

			if (inString) {
				normalized.append(ch);
				if (escaping) {
					escaping = false;
				} else if (ch == '\\') {
					escaping = true;
				} else if (ch == '"') {
					inString = false;
				}
				lineStart = ch == '\n' || ch == '\r';
				continue;
			}

			if (lineStart) {
				if (ch == '\t') {
					normalized.append("  ");
					continue;
				}

				if (ch == ' ') {
					normalized.append(ch);
					continue;
				}
			}

			if (ch == '"') {
				inString = true;
				normalized.append(ch);
				lineStart = false;
				continue;
			}

			if (ch == '/' && next == '/') {
				inLineComment = true;
				i++;
				continue;
			}

			if (ch == '/' && next == '*') {
				inBlockComment = true;
				i++;
				continue;
			}

			normalized.append(ch);
			lineStart = ch == '\n' || ch == '\r';
		}

		return normalized.toString();
	}

	/**
	 * Reads a specific statistic from a player's stats JSON file.
	 *
	 * @param path The path to the JSON file
	 * @param type The stat type (e.g., "minecraft:custom")
	 * @param stat The stat name (e.g., "minecraft:deaths")
	 * @return The stat value, or 0 if not found (read and parse failures are swallowed)
	 */
	public static int getStat(Path path, String type, String stat) {
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			JsonNode root = JSON_MAPPER.readTree(reader);
			JsonNode typeNode = root.path("stats").path(type);
			JsonNode statNode = typeNode.path(stat);
			if (!statNode.isMissingNode()) {
				return statNode.asInt();
			}
		} catch (Exception ignored) {
		}
		return 0;
	}
}
