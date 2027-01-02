package com.xujiayao.discord_mc_chat.utils;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static com.xujiayao.discord_mc_chat.Constants.JSON_MAPPER;
import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Validates YAML structure, versions and required settings against the selected template.
 *
 * @author Xujiayao
 */
public final class YamlUtils {
	private static final Set<String> REQUIRED_MODIFIED_KEYS = Set.of(
			"discord.bot.token", "multi_server.server_name", "multi_server.connection.shared_secret");

	private YamlUtils() {
	}

	public static boolean validate(JsonNode userConfig, JsonNode templateConfig, boolean errorOnUnmodified) {
		if (errorOnUnmodified && userConfig.equals(templateConfig)) {
			LOGGER.error(I18nManager.getDmccTranslation("utils.yaml.unmodified"));
			return false;
		}

		JsonNode version = userConfig.path("version");
		int expected = templateConfig.path("version").asInt();
		if (!version.isInt() || version.asInt() != expected) {
			String actual = version.isMissingNode() ? "<missing>" : version.asString();
			LOGGER.error(I18nManager.getDmccTranslation("utils.yaml.version_mismatch", expected, actual));
			LOGGER.error(I18nManager.getDmccTranslation("utils.yaml.upgrade_prompt"));
			return false;
		}

		if (templateConfig.path("permissions").has("user_mappings")) {
			templateConfig = withMappingShapes(templateConfig);
		}
		Validation check = new Validation();
		check.compare(templateConfig, userConfig, "");
		return check.report();
	}

	/** Empty permission lists grant nothing by default. Use item shapes only during validation. */
	private static JsonNode withMappingShapes(JsonNode template) {
		var copy = template.deepCopy();
		var permissions = (ObjectNode) copy.path("permissions");
		try (var stream = YamlUtils.class.getResourceAsStream("/schema/permission_mappings.json")) {
			if (stream == null) throw new IllegalStateException("Missing permission mapping schema");
			JsonNode shapes = JSON_MAPPER.readTree(stream).required(template.path("mode").asString());
			for (String key : List.of("user_mappings", "role_mappings")) {
				permissions.set(key, shapes.required(key));
			}
		} catch (IOException e) {
			throw new IllegalStateException("Cannot read permission mapping schema", e);
		}
		return copy;
	}

	/** Collects sorted paths during one traversal. Values can contain credentials and stay out of diagnostics. */
	private static final class Validation {
		private final Set<String> missing = new TreeSet<>();
		private final Set<String> extra = new TreeSet<>();
		private final Set<String> types = new TreeSet<>();
		private final Set<String> unchanged = new TreeSet<>();
		private final Set<String> invalid = new TreeSet<>();

		void compare(JsonNode template, JsonNode node, String path) {
			if (node.isMissingNode()) {
				missing.add(path);
			} else if (template.getNodeType() != node.getNodeType()) {
				// A list with no YAML entries may be written as a bare key.
				if (template.isArray() && node.isNull()) return;
				types.add((path.isEmpty() ? "(root)" : path) + ": " + template.getNodeType() + " / " + node.getNodeType());
			} else if (template.isObject()) {
				String prefix = path.isEmpty() ? "" : path + ".";
				for (var field : template.properties()) {
					compare(field.getValue(), node.path(field.getKey()), prefix + field.getKey());
				}
				for (String key : node.propertyNames()) {
					if (!template.has(key)) extra.add(prefix + key);
				}
			} else if (template.isArray() && !template.isEmpty()) {
				for (int i = 0; i < node.size(); i++) {
					compare(template.get(0), node.get(i), path + "[" + i + "]");
				}
			} else if (REQUIRED_MODIFIED_KEYS.contains(path)) {
				if (node.equals(template)) unchanged.add(path);
				else if (node.asString().isBlank()) invalid.add(path);
			} else if (path.equals("multi_server.connection.port")) {
				checkRange(node, path, 1, 65535);
			} else if (path.startsWith("permissions.command_levels.") || (path.startsWith("permissions.") && path.endsWith(".op_level"))) {
				checkRange(node, path, -1, 4);
			}
		}

		private void checkRange(JsonNode value, String path, int min, int max) {
			if (!value.isInt() || value.intValue() < min || value.intValue() > max) {
				invalid.add(path + " (" + min + "–" + max + ")");
			}
		}

		boolean report() {
			log("utils.yaml.unrecognized_keys", extra);
			log("utils.yaml.missing_keys", missing);
			log("utils.yaml.type_mismatch", types);
			log("utils.yaml.unchanged_keys", unchanged);
			log("utils.yaml.invalid_values", invalid);
			return extra.isEmpty() && missing.isEmpty() && types.isEmpty() && unchanged.isEmpty() && invalid.isEmpty();
		}

		private void log(String key, Set<String> issues) {
			if (issues.isEmpty()) return;
			LOGGER.error(I18nManager.getDmccTranslation(key));
			for (String issue : issues) LOGGER.error("  - {}", issue);
		}
	}
}
