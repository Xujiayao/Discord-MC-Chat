package com.xujiayao.discord_mc_chat.config;

import com.xujiayao.discord_mc_chat.utils.CryptUtils;
import com.xujiayao.discord_mc_chat.utils.StringUtils;
import com.xujiayao.discord_mc_chat.utils.YamlUtils;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;
import static com.xujiayao.discord_mc_chat.Constants.YAML_MAPPER;

/**
 * Loads the mode-specific configuration and publishes validated settings.
 *
 * @author Xujiayao
 */
public final class ConfigManager {

	private static final Path CONFIG_FILE_PATH = Paths.get("./config/discord_mc_chat/config.yml");

	private static final int PATH_PARTS_CACHE_MAX_ENTRIES = 256;

	// Path segments remain valid across reloads; values always come from the current tree.
	private static final Map<String, String[]> PATH_PARTS_CACHE = new ConcurrentHashMap<>();

	/** Keeps the server index and its source tree in the same reload generation. */
	private record Snapshot(JsonNode root, ServerDirectory servers) {}
	private static volatile Snapshot config = snapshot(YAML_MAPPER.missingNode());

	private static Snapshot snapshot(JsonNode root) {
		return new Snapshot(root, new ServerDirectory(root));
	}

	public static ServerDirectory servers() {
		return config.servers();
	}

	private ConfigManager() {
	}

	public static boolean load() {
		Mode expectedMode = ModeManager.getMode();
		String configTemplatePath = "/config/config_" + expectedMode + ".yml";

		try {
			Files.createDirectories(CONFIG_FILE_PATH.getParent());
			if (!Files.exists(CONFIG_FILE_PATH) || Files.size(CONFIG_FILE_PATH) == 0) {
				LOGGER.error(I18nManager.getDmccTranslation("utils.config.config.not_found"));
				LOGGER.info(I18nManager.getDmccTranslation("utils.config.config.creating", CONFIG_FILE_PATH));
				LOGGER.info(I18nManager.getDmccTranslation("utils.config.config.edit_prompt", CONFIG_FILE_PATH));

				try (InputStream inputStream = ConfigManager.class.getResourceAsStream(configTemplatePath)) {
					if (inputStream == null) {
						throw new IOException("Default config template not found: " + configTemplatePath);
					}

					String template = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);

					template = template.replace("language: \"to_be_auto_replaced\"", StringUtils.format("language: \"{}\"", I18nManager.getLanguage()));

					if (expectedMode == Mode.STANDALONE) {
						String randomSecret = CryptUtils.generateRandomString(32);
						template = template.replace("shared_secret: \"to_be_auto_replaced\"", StringUtils.format("shared_secret: \"{}\"", randomSecret));
					}

					Files.writeString(CONFIG_FILE_PATH, template, StandardCharsets.UTF_8);
				}

				return false;
			}

			JsonNode userConfig;
			try (Reader reader = Files.newBufferedReader(CONFIG_FILE_PATH, StandardCharsets.UTF_8)) {
				userConfig = YAML_MAPPER.readTree(reader);
			}

			String configMode = userConfig.path("mode").asString();
			if (!expectedMode.toString().equals(configMode)) {
				LOGGER.error(I18nManager.getDmccTranslation("utils.config.config.mode_mismatch"));
				LOGGER.error(I18nManager.getDmccTranslation("utils.config.config.mode_mismatch_detail", expectedMode, configMode));
				LOGGER.error(I18nManager.getDmccTranslation("utils.config.config.backup_prompt"));
				return false;
			}

			JsonNode templateConfig;
			try (InputStream templateStream = ConfigManager.class.getResourceAsStream(configTemplatePath)) {
				if (templateStream == null) {
					throw new IOException("Default config template not found: " + configTemplatePath);
				}
				templateConfig = YAML_MAPPER.readTree(templateStream);
			}

			if (!YamlUtils.validate(userConfig, templateConfig, true)) {
				LOGGER.error(I18nManager.getDmccTranslation("utils.config.config.validation_failed"));
				return false;
			}

			config = snapshot(userConfig);
			return true;
		} catch (IOException e) {
			LOGGER.error(I18nManager.getDmccTranslation("utils.config.config.load_failed"), e);
			return false;
		}
	}

	public static JsonNode getConfigNode(String path) {
		JsonNode node = config.root();
		if (node.isMissingNode()) return node;

		for (String part : pathParts(path)) {
			if (node.isMissingNode() || node.isNull()) {
				LOGGER.warn(I18nManager.getDmccTranslation("utils.config.config.path_not_found", path));
				return node;
			}
			node = node.path(part);
		}

		return node;
	}

	private static String[] pathParts(String path) {
		String[] cached = PATH_PARTS_CACHE.get(path);
		if (cached != null) {
			return cached;
		}

		String[] parts = path.split("\\.");
		if (PATH_PARTS_CACHE.size() >= PATH_PARTS_CACHE_MAX_ENTRIES) {
			PATH_PARTS_CACHE.clear();
		}
		PATH_PARTS_CACHE.put(path, parts);
		return parts;
	}

	/** Missing and null nodes yield null; typed overloads can supply a fallback. */
	public static <T> T getValue(String path, Function<JsonNode, T> converter) {
		JsonNode node = getConfigNode(path);

		if (node.isMissingNode() || node.isNull()) {
			return null;
		}

		return converter.apply(node);
	}

	public static String getString(String path) {
		return getValue(path, JsonNode::asString);
	}

	public static String getString(String path, String defaultValue) {
		String value = getValue(path, JsonNode::asString);
		return value == null ? defaultValue : value;
	}

	public static Integer getInt(String path) {
		return getValue(path, JsonNode::asInt);
	}

	public static int getInt(String path, int defaultValue) {
		Integer value = getValue(path, JsonNode::asInt);
		return value == null ? defaultValue : value;
	}

	public static double getDouble(String path, double defaultValue) {
		Double value = getValue(path, JsonNode::asDouble);
		return value == null ? defaultValue : value;
	}

	public static Boolean getBoolean(String path) {
		return getValue(path, JsonNode::asBoolean);
	}

	public static boolean getBoolean(String path, boolean defaultValue) {
		Boolean value = getValue(path, JsonNode::asBoolean);
		return value == null ? defaultValue : value;
	}
}
