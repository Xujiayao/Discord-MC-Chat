package com.xujiayao.discord_mc_chat.config;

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
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;
import static com.xujiayao.discord_mc_chat.Constants.YAML_MAPPER;

/**
 * Loads internal translations and the active language's editable message templates.
 *
 * @author Xujiayao
 */
public final class I18nManager {

	// Publish a complete translation table on reload. Readers never mutate it.
	private static volatile Map<String, String> dmccTranslations = new HashMap<>();

	private static final Path CUSTOM_MESSAGES_DIR = Paths.get("./config/discord_mc_chat/custom_messages");
	private static volatile String language = detectLanguage();
	private static volatile JsonNode customMessages;

	private I18nManager() {
	}

	public static String getLanguage() {
		return language;
	}

	public static String detectLanguage() {
		String code = Locale.getDefault().toString().toLowerCase(Locale.ROOT);

		if (I18nManager.class.getResource("/lang/" + code + ".yml") != null) {
			return code;
		}

		return "en_us";
	}

	public static boolean loadInternalTranslationsOnly() {
		if (dmccTranslations.isEmpty()) {
			if (!checkLanguageResources()) {
				return false;
			}

			return loadDmccTranslations();
		}
		return true;
	}

	public static boolean load(String lang) {
		language = lang;

		if (!checkLanguageResources()) {
			return false;
		}

		if (!loadDmccTranslations()) {
			return false;
		}

		if (ModeManager.getMode().isHub() && !loadCustomMessages()) {
			return false;
		}

		LOGGER.info(I18nManager.getDmccTranslation("utils.i18n.fully_loaded"));
		return true;
	}

	private static boolean checkLanguageResources() {
		if (I18nManager.class.getResource("/config/custom_messages/" + language + ".yml") == null
				|| I18nManager.class.getResource("/lang/" + language + ".yml") == null) {
			LOGGER.error(I18nManager.getDmccTranslation("utils.i18n.language_not_supported", language));
			LOGGER.info(I18nManager.getDmccTranslation("utils.i18n.contribute"));
			LOGGER.info(I18nManager.getDmccTranslation("utils.i18n.contribute_link"));
			return false;
		}

		return true;
	}

	private static boolean loadDmccTranslations() {
		String resourcePath = "/lang/" + language + ".yml";

		Map<String, String> translations = new HashMap<>();

		try (InputStream inputStream = I18nManager.class.getResourceAsStream(resourcePath)) {
			JsonNode rootNode = YAML_MAPPER.readTree(inputStream);
			flattenJsonToMap(rootNode, "", translations);
		} catch (IOException e) {
			LOGGER.error(I18nManager.getDmccTranslation("utils.i18n.load_failed", resourcePath), e);
			return false;
		}

		dmccTranslations = translations;
		return true;
	}

	private static boolean loadCustomMessages() {
		try {
			Files.createDirectories(CUSTOM_MESSAGES_DIR);
			Path customMessagesPath = CUSTOM_MESSAGES_DIR.resolve(language + ".yml");
			String templatePath = "/config/custom_messages/" + language + ".yml";

			if (!Files.exists(customMessagesPath) || Files.size(customMessagesPath) == 0) {
				try (InputStream inputStream = I18nManager.class.getResourceAsStream(templatePath)) {
					if (inputStream == null) {
						throw new IOException("Default custom messages template not found: " + templatePath);
					}
					Files.copy(inputStream, customMessagesPath, StandardCopyOption.REPLACE_EXISTING);

					LOGGER.warn(I18nManager.getDmccTranslation("utils.i18n.custom_not_found", language));
					LOGGER.warn(I18nManager.getDmccTranslation("utils.i18n.custom_creating", customMessagesPath));
					LOGGER.warn(I18nManager.getDmccTranslation("utils.i18n.using_default"));
					LOGGER.warn(I18nManager.getDmccTranslation("utils.i18n.custom_edit_prompt", customMessagesPath));
				}
			}

			JsonNode userMessages;
			try (Reader reader = Files.newBufferedReader(customMessagesPath, StandardCharsets.UTF_8)) {
				userMessages = YAML_MAPPER.readTree(reader);
			}

			JsonNode templateMessages;
			try (InputStream templateStream = I18nManager.class.getResourceAsStream(templatePath)) {
				templateMessages = YAML_MAPPER.readTree(templateStream);
			}

			if (!YamlUtils.validate(userMessages, templateMessages, false)) {
				LOGGER.error(I18nManager.getDmccTranslation("utils.i18n.custom_validation_failed"));
				return false;
			}

			customMessages = userMessages;
			return true;
		} catch (IOException e) {
			LOGGER.error(I18nManager.getDmccTranslation("utils.i18n.custom_load_failed"), e);
		}

		return false;
	}

	/** Formats an internal translation or returns its key if missing. */
	public static String getDmccTranslation(String key, Object... args) {
		String translation = dmccTranslations.getOrDefault(key, key);
		return StringUtils.format(translation, args);
	}

	public static JsonNode getCustomMessages() {
		return customMessages;
	}

	private static void flattenJsonToMap(JsonNode node, String path, Map<String, String> map) {
		if (node.isObject()) {
			String prefix = path.isEmpty() ? "" : path + ".";
			for (Map.Entry<String, JsonNode> field : node.properties()) {
				flattenJsonToMap(field.getValue(), prefix + field.getKey(), map);
			}
		} else if (node.isString()) {
			map.put(path, node.asString());
		}
	}
}
