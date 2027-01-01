package com.xujiayao.discord_mc_chat;

import com.xujiayao.discord_mc_chat.client.ChatSession;
import com.xujiayao.discord_mc_chat.client.ClientDMCC;
import com.xujiayao.discord_mc_chat.commands.CommandManager;
import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.server.ServerDMCC;
import com.xujiayao.discord_mc_chat.server.discord.ChannelUpdateManager;
import com.xujiayao.discord_mc_chat.server.linking.VerificationCodeManager;
import com.xujiayao.discord_mc_chat.server.linking.OpSyncManager;
import com.xujiayao.discord_mc_chat.update.UpdateCheckManager;
import com.xujiayao.discord_mc_chat.utils.CryptUtils;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.xujiayao.discord_mc_chat.Constants.IS_MINECRAFT_ENV;
import static com.xujiayao.discord_mc_chat.Constants.LOGGER;
import static com.xujiayao.discord_mc_chat.Constants.OK_HTTP_CLIENT;
import static com.xujiayao.discord_mc_chat.Constants.VERSION;

/**
 * The main class of Discord-MC-Chat (DMCC).
 *
 * @author Xujiayao
 */
public final class DMCC {

	private static ServerDMCC serverInstance;
	private static ClientDMCC clientInstance;

	private DMCC() {
	}

	/**
	 * Initialize DMCC. Blocks until initialization is complete.
	 *
	 * @return true if initialization is successful, false otherwise
	 */
	public static boolean init() {
		try (ExecutorService executor = Executors.newSingleThreadExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-Init"))) {
			return executor.submit(() -> {
				if (!I18nManager.loadInternalTranslationsOnly()) {
					// Should not happen! Not translated, as translations failed to load
					LOGGER.warn("DMCC will not continue initialization due to internal language file issues.");
					LOGGER.warn("This is a critical error, please report it to the developer!");
					return false;
				}

				// Check if running in headless mode
				if (System.console() == null && !IS_MINECRAFT_ENV) {
					// Likely started by double-clicking the JAR in a GUI; warn the user to start from the command line
					LOGGER.warn(I18nManager.getDmccTranslation("main.init.headless.detected"));
					LOGGER.warn(I18nManager.getDmccTranslation("main.init.headless.not_supported"));
					LOGGER.warn(I18nManager.getDmccTranslation("main.init.headless.usage", VERSION));

					return false;
				}

				// Pad the version string to ensure consistent formatting in the banner
				String versionString = "%-34s".formatted(Constants.VERSION_DISPLAY);

				LOGGER.info("┌─────────────────────────────────────────────────────────────────────────────────┐");
				LOGGER.info("│  ____  _                       _       __  __  ____       ____ _           _    │");
				LOGGER.info("│ |  _ \\(_)___  ___ ___  _ __ __| |     |  \\/  |/ ___|     / ___| |__   __ _| |_  │");
				LOGGER.info("│ | | | | / __|/ __/ _ \\| '__/ _` |_____| |\\/| | |   _____| |   | '_ \\ / _` | __| │");
				LOGGER.info("│ | |_| | \\__ \\ (_| (_) | | | (_| |_____| |  | | |__|_____| |___| | | | (_| | |_  │");
				LOGGER.info("│ |____/|_|___/\\___\\___/|_|  \\__,_|     |_|  |_|\\____|     \\____|_| |_|\\__,_|\\__| │");
				LOGGER.info("│                                                                                 │");
				LOGGER.info("│ Discord-MC-Chat (DMCC) {} Discord-MC-Chat Docs: │", versionString);
				LOGGER.info("│ By Xujiayao                                          https://dmcc.xujiayao.com/ │");
				LOGGER.info("└─────────────────────────────────────────────────────────────────────────────────┘");

				if (IS_MINECRAFT_ENV) {
					LOGGER.info(I18nManager.getDmccTranslation("main.init.info_minecraft_env"));
				} else {
					LOGGER.info(I18nManager.getDmccTranslation("main.init.info_standalone_env"));
				}

				// On failure: return false. Minecraft keeps running and the user can reload; standalone exits.

				boolean configs = !ModeManager.load()
						|| !ConfigManager.load()
						|| !I18nManager.load(ConfigManager.getString("language", I18nManager.detectLanguage()));

				// Initialize command system after internal translations and operating mode are loaded
				CommandManager.initialize();

				if (configs) {
					if (IS_MINECRAFT_ENV) {
						LOGGER.warn(I18nManager.getDmccTranslation("main.init.minecraft_reload_prompt"));
					} else {
						LOGGER.warn(I18nManager.getDmccTranslation("main.init.standalone_reload_prompt"));
					}
					return false;
				}

				switch (ModeManager.getMode()) {
					case "single_server" -> {
						// Generate ephemeral credentials for internal loopback connection
						String internalServerName = "Internal";
						String internalSharedSecret = CryptUtils.generateRandomString(32);

						// Server instance verifies the client with the secret; client authenticates with the same one
						serverInstance = new ServerDMCC("127.0.0.1", 0, internalSharedSecret);
						int port = serverInstance.start();

						if (port == -1) {
							LOGGER.error(I18nManager.getDmccTranslation("main.init.failed"));
							return false;
						}

						// The loopback port is ephemeral on every reload, so it cannot be part of the identity:
						// otherwise reloads would always look like a server change and drop buffered events.
						clientInstance = new ClientDMCC("127.0.0.1", port, internalServerName, internalSharedSecret,
								"single_server/" + internalServerName);
						if (!clientInstance.start()) {
							LOGGER.error(I18nManager.getDmccTranslation("main.init.failed"));
							return false;
						}
					}
					case "multi_server_client" -> {
						String host = ConfigManager.getString("multi_server.connection.host");
						int port = ConfigManager.getInt("multi_server.connection.port");
						String name = ConfigManager.getString("multi_server.server_name");
						String secret = ConfigManager.getString("multi_server.connection.shared_secret");

						clientInstance = new ClientDMCC(host, port, name, secret);
						if (!clientInstance.start()) {
							LOGGER.error(I18nManager.getDmccTranslation("main.init.failed"));
							return false;
						}
					}
					case "standalone" -> {
						String host = ConfigManager.getString("multi_server.connection.host");
						int port = ConfigManager.getInt("multi_server.connection.port");
						String secret = ConfigManager.getString("multi_server.connection.shared_secret");

						serverInstance = new ServerDMCC(host, port, secret);
						if (serverInstance.start() == -1) {
							LOGGER.error(I18nManager.getDmccTranslation("main.init.failed"));
							return false;
						}
					}
					default -> {
						// A mode that ModeManager did not hand out must not silently count as a successful
						// initialization (and with an empty mode no instance at all would have been started).
						LOGGER.error(I18nManager.getDmccTranslation("main.init.failed"));
						return false;
					}
				}

				UpdateCheckManager.start();
				LOGGER.info(I18nManager.getDmccTranslation("main.init.success"));
				return true;
			}).get();
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("main.init.failed"), e);
			return false;
		}
	}

	/**
	 * @return true if shutdown is successful, false otherwise
	 */
	public static boolean shutdown() {
		return shutdownInternal(false);
	}

	private static boolean shutdownInternal(boolean forReload) {
		try (ExecutorService executor = Executors.newSingleThreadExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-Shutdown"))) {
			return executor.submit(() -> {
				UpdateCheckManager.shutdown();
				OpSyncManager.shutdown();

				// Clear the network manager references first
				NetworkManager.clear();

				// The standalone process owns the Discord channels and is about to disconnect the bot, so push
				// the offline state now. After DiscordManager.shutdown() the channel update manager can no
				// longer send anything. Reloads are skipped to avoid a short offline flicker.
				if (!forReload) {
					ChannelUpdateManager.updateOfflineForStandaloneShutdownAndWait();
				}

				if (clientInstance != null) {
					if (forReload) {
						ClientDMCC.preserveLogTailerOnNextShutdown();
					}
					clientInstance.shutdown();
					clientInstance = null;
				}
				ChatSession.clear();
				if (serverInstance != null) {
					serverInstance.shutdown();
					serverInstance = null;
				}

				CommandManager.shutdown();

				VerificationCodeManager.clear();

				// Do NOT clear event handlers here. They are registered once during mod initialization
				// and should persist across DMCC reloads.

				// OK_HTTP_CLIENT is static final. We should NOT shut down its dispatcher executor
				// because it would prevent the client from being reused after a reload.
				try {
					OK_HTTP_CLIENT.connectionPool().evictAll();
				} catch (Exception e) {
					LOGGER.error(I18nManager.getDmccTranslation("main.shutdown.okhttp_failed"), e);
					return false;
				}

				LOGGER.info(I18nManager.getDmccTranslation("main.shutdown.success"));
				return true;
			}).get();
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("main.shutdown.failed"), e);
			return false;
		}
	}

	/**
	 * Re-initializes only if shutdown succeeded.
	 *
	 * @return true if reload is successful, false otherwise
	 */
	public static boolean reload() {
		return shutdownInternal(true) && init();
	}
}
