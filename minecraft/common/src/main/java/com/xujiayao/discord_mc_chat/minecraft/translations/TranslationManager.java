package com.xujiayao.discord_mc_chat.minecraft.translations;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.utils.EnvironmentUtils;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import com.xujiayao.discord_mc_chat.utils.HttpUtils;
import com.xujiayao.discord_mc_chat.utils.JsonUtils;
import com.xujiayao.discord_mc_chat.utils.StringUtils;
import com.xujiayao.discord_mc_chat.utils.TranslationFileUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.resources.IoSupplier;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Stream;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Builds the game translation table from vanilla, mods, data packs and resource packs.
 *
 * @author Xujiayao
 */
public final class TranslationManager {

	private static final Path CACHE_DIR = Path.of("./config/discord_mc_chat/cache/lang");
	private static volatile TranslationManager current;

	private final MinecraftServer server;
	private final ExecutorService worker = Executors.newSingleThreadExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-Translations"));
	private volatile Snapshot snapshot = new Snapshot(Map.of());
	private volatile Load requested;

	/** Each published dictionary has its own missing-key diagnostics. */
	private record Snapshot(Map<String, String> entries, Set<String> warned) {
		Snapshot(Map<String, String> entries) {
			this(entries, ConcurrentHashMap.newKeySet());
		}
	}

	/** Identity also distinguishes consecutive reloads of the same language. */
	private record Load(String language) {}

	private TranslationManager(MinecraftServer server) {
		this.server = server;
		requested = new Load(I18nManager.getLanguage());
	}

	public static void start(MinecraftServer server) {
		TranslationManager manager = new TranslationManager(server);
		current = manager;
		manager.prepare(manager.requested, true);
	}

	public static void stop() {
		TranslationManager manager = current;
		current = null;
		if (manager != null) manager.worker.shutdownNow();
	}

	public static void reload() {
		TranslationManager manager = current;
		if (manager != null) manager.request(I18nManager.getLanguage(), true);
	}

	private void request(String language, boolean force) {
		Load load;
		synchronized (this) {
			if (!force && requested.language().equals(language)) return;
			load = requested = new Load(language);
		}
		server.execute(() -> prepare(load, false));
	}

	private void prepare(Load load, boolean startup) {
		if (current != this || requested != load) return;
		String language = load.language();
		List<String> locales = "en_us".equals(language) ? List.of(language) : List.of(language, "en_us");
		// Selected packs can have mod-supplied openers. Keep their lifetime on the game thread.
		Map<String, Map<String, String>> packs = new HashMap<>();
		for (String locale : locales) {
			Map<String, String> entries = new HashMap<>();
			if (!readPacks(locale, entries) && !startup) return;
			packs.put(locale, entries);
		}

		Runnable refresh = () -> {
			try {
				Map<String, String> loaded = new HashMap<>();
				int count = 0;
				for (String locale : locales) {
					if (current != this || requested != load) return;
					if (!loadTranslations(locale, packs.get(locale), loaded) && !startup) return;
					if (locale.equals(language)) count = loaded.size();
				}
				synchronized (this) {
					if (current != this || requested != load || !language.equals(I18nManager.getLanguage())) return;
					snapshot = new Snapshot(loaded);
				}
				LOGGER.info(I18nManager.getDmccTranslation("minecraft.translations.loaded", count, loaded.size(), language));
			} catch (RuntimeException e) {
				LOGGER.error(I18nManager.getDmccTranslation("minecraft.translations.init_failed"), e);
			}
		};
		if (startup) refresh.run();
		else if (current == this && requested == load) {
			try {
				worker.execute(refresh);
			} catch (RejectedExecutionException e) {
				if (!worker.isShutdown()) throw e;
			}
		}
	}

	/**
	 * @return The translated and formatted string, or the key if not found
	 */
	public static String get(String key, Object... args) {
		return translate(dictionary(), key, args);
	}

	private static Snapshot dictionary() {
		TranslationManager manager = current;
		if (manager == null) return null;
		String language = I18nManager.getLanguage();
		if (!language.equals(manager.requested.language())) manager.request(language, false);
		return manager.snapshot;
	}

	private static String translate(Snapshot dictionary, String key, Object... args) {
		String translation = dictionary == null ? null : dictionary.entries().get(key);
		if (translation == null && dictionary != null && dictionary.warned().add(key)) {
			LOGGER.warn(I18nManager.getDmccTranslation("minecraft.translations.key_not_found", key));
		}
		// Some data packs use a format string as the translation key.
		return StringUtils.format(translation == null ? key : translation, args);
	}

	/**
	 * Resolves {@code TranslatableContents} against the configured language.
	 */
	public static String get(Component component) {
		return translate(dictionary(), component);
	}

	private static String translate(Snapshot dictionary, Component component) {
		if (component == null) {
			return "";
		}

		if (component.getContents() instanceof TranslatableContents translatable) {
			String key = translatable.getKey();
			Object[] args = translatable.getArgs();

			Object[] translatedArgs = new Object[args.length];
			for (int i = 0; i < args.length; i++) {
				if (args[i] instanceof Component argComponent) {
					translatedArgs[i] = translate(dictionary, argComponent);
				} else {
					translatedArgs[i] = args[i];
				}
			}

			return translate(dictionary, key, translatedArgs);
		}

		return component.getString();
	}

	private static boolean loadTranslations(String language, Map<String, String> packs, Map<String, String> target) {
		boolean success = true;
		try {
			String version = EnvironmentUtils.getMinecraftVersion();
			String fileName = StringUtils.format("{}-{}.json", language, version);

			Files.createDirectories(CACHE_DIR);
			Path langCachePath = CACHE_DIR.resolve(fileName);

			boolean loaded = false;
			if (Files.exists(langCachePath)) {
				try (BufferedReader cacheReader = Files.newBufferedReader(langCachePath, StandardCharsets.UTF_8)) {
					Map<String, String> entries = JsonUtils.toStringMap(cacheReader);
					entries.forEach(target::putIfAbsent);

					LOGGER.info(I18nManager.getDmccTranslation("minecraft.translations.cache_loaded", language, version));
					loaded = true;
				} catch (Exception e) {
					LOGGER.error(I18nManager.getDmccTranslation("minecraft.translations.cache_read_failed"), e);
					Files.delete(langCachePath);
				}
			}

			if (!loaded) {
				LOGGER.info(I18nManager.getDmccTranslation("minecraft.translations.downloading", language, version));
				String url = "https://cdn.jsdelivr.net/gh/InventivetalentDev/minecraft-assets@" + version + "/assets/minecraft/lang/" + language + ".json";

				try {
					String jsonContent = HttpUtils.get(url);
					Map<String, String> entries = JsonUtils.toStringMap(jsonContent);
					Files.writeString(langCachePath, jsonContent);
					entries.forEach(target::putIfAbsent);

					LOGGER.info(I18nManager.getDmccTranslation("minecraft.translations.downloaded", language, Files.size(langCachePath)));
				} catch (Exception e) {
					success = false;
					LOGGER.error(I18nManager.getDmccTranslation("minecraft.translations.download_failed", language, version), e);
				}
			}
		} catch (Exception e) {
			success = false;
			LOGGER.error(I18nManager.getDmccTranslation("minecraft.translations.official_load_failed"), e);
		}

		success &= readArchives(Path.of("mods"), language, target, true);
		packs.forEach(target::putIfAbsent);
		success &= readArchives(Path.of("resourcepacks"), language, target, false);
		return success;
	}

	static boolean readArchives(Path directory, String language, Map<String, String> target, boolean mods) {
		if (!Files.isDirectory(directory)) return true;
		boolean success = true;
		try (Stream<Path> files = Files.list(directory)) {
			for (Path file : files.filter(TranslationFileUtils::isTranslationArchive).toList()) {
				if (mods && !file.toString().endsWith(".jar")) continue;
				try {
					TranslationFileUtils.loadFromZip(file, language).forEach(target::putIfAbsent);
				} catch (IOException | RuntimeException e) {
					success = false;
					if (mods) {
						String key = e instanceof IOException || e instanceof java.nio.file.ProviderNotFoundException
								? "minecraft.translations.jar_open_failed" : "minecraft.translations.mod_load_failed";
						LOGGER.error(I18nManager.getDmccTranslation(key) + " (" + file.getFileName() + ")", e);
					} else {
						LOGGER.error(I18nManager.getDmccTranslation("minecraft.translations.resourcepack_load_failed", file.getFileName()), e);
					}
				}
			}
		} catch (IOException | RuntimeException e) {
			success = false;
			LOGGER.error(I18nManager.getDmccTranslation(mods ? "minecraft.translations.mods_scan_failed"
					: "minecraft.translations.resourcepacks_scan_failed"), e);
		}
		return success;
	}

	private boolean readPacks(String language, Map<String, String> target) {
		boolean success = true;
		try {
			for (Pack pack : server.getPackRepository().getSelectedPacks()) {
				try (var resources = pack.open()) {
					var iterator = resources.iterator();
					while (iterator.hasNext()) try (PackResources resource = iterator.next()) {
						for (String namespace : resource.getNamespaces(PackType.CLIENT_RESOURCES)) {
							IoSupplier<InputStream> supplier = resource.getResource(PackType.CLIENT_RESOURCES,
									Identifier.fromNamespaceAndPath(namespace, "lang/" + language + ".json"));
							if (supplier == null) continue;
							try (InputStream is = supplier.get()) {
								JsonUtils.toStringMap(is).forEach(target::putIfAbsent);
							} catch (Exception e) {
								success = false;
								LOGGER.error(I18nManager.getDmccTranslation("minecraft.translations.datapack_load_failed"), e);
							}
						}
					}
				}
			}
		} catch (Exception e) {
			success = false;
			LOGGER.error(I18nManager.getDmccTranslation("minecraft.translations.datapack_load_failed"), e);
		}
		return success;
	}
}
