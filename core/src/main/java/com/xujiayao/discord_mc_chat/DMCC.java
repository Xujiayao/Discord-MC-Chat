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
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager;
import com.xujiayao.discord_mc_chat.server.linking.OpSyncManager;
import com.xujiayao.discord_mc_chat.server.linking.VerificationCodeManager;
import com.xujiayao.discord_mc_chat.update.UpdateCheckManager;
import com.xujiayao.discord_mc_chat.utils.CryptUtils;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;

import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static com.xujiayao.discord_mc_chat.Constants.IS_MINECRAFT_ENV;
import static com.xujiayao.discord_mc_chat.Constants.LOGGER;
import static com.xujiayao.discord_mc_chat.Constants.OK_HTTP_CLIENT;
import static com.xujiayao.discord_mc_chat.Constants.VERSION;

/**
 * Coordinates startup, reload and shutdown of the game client and hub.
 *
 * @author Xujiayao
 */
public final class DMCC {
	private static ServerDMCC serverInstance;
	private static ClientDMCC clientInstance;
	private static boolean stopped;

	private DMCC() {
	}

	public static synchronized boolean init() {
		stopped = false;
		return runLifecycle("DMCC-Init", DMCC::start);
	}

	public static synchronized boolean reload() {
		if (stopped) return false;
		return runLifecycle("DMCC-Reload", () -> stop(true) && start());
	}

	public static synchronized boolean shutdown() {
		boolean success = runLifecycle("DMCC-Shutdown", () -> stop(false));
		// A terminal shutdown racing a queued reload must leave the process stopped.
		stopped = success || IS_MINECRAFT_ENV;
		return success;
	}

	/** The worker inherits the mod class loader even when the caller is a JVM shutdown hook. */
	private static boolean runLifecycle(String name, Callable<Boolean> action) {
		try (var worker = Executors.newSingleThreadExecutor(ExecutorServiceUtils.newThreadFactory(name))) {
			return worker.submit(action).get();
		} catch (Exception e) {
			if (e instanceof InterruptedException) Thread.currentThread().interrupt();
			LOGGER.error(I18nManager.getDmccTranslation("DMCC-Init".equals(name) ? "main.init.failed" : "main.shutdown.failed"), e);
			return false;
		}
	}

	private static boolean start() {
		boolean ready = false;
		try {
			if (!I18nManager.loadInternalTranslationsOnly()) {
				LOGGER.error("Failed to load DMCC's internal translations.");
				return false;
			}
			if (System.console() == null && !IS_MINECRAFT_ENV) {
				LOGGER.warn(I18nManager.getDmccTranslation("main.init.headless.detected"));
				LOGGER.warn(I18nManager.getDmccTranslation("main.init.headless.not_supported"));
				LOGGER.warn(I18nManager.getDmccTranslation("main.init.headless.usage", VERSION));
				return false;
			}

			printBanner();
			if (!ModeManager.load() || !ConfigManager.load()
					|| !I18nManager.load(ConfigManager.getString("language", I18nManager.detectLanguage()))) {
				LOGGER.warn(I18nManager.getDmccTranslation(IS_MINECRAFT_ENV
						? "main.init.minecraft_reload_prompt" : "main.init.standalone_reload_prompt"));
				return false;
			}
			if (!startServices()) {
				LOGGER.error(I18nManager.getDmccTranslation("main.init.failed"));
				return false;
			}
			UpdateCheckManager.start();
			CommandManager.initialize(true);
			ready = true;
			LOGGER.info(I18nManager.getDmccTranslation("main.init.success"));
			return true;
		} catch (RuntimeException e) {
			LOGGER.error(I18nManager.getDmccTranslation("main.init.failed"), e);
			return false;
		} finally {
			if (!ready) {
				if (serverInstance != null || clientInstance != null) closeServices(true);
				CommandManager.initialize(false);
			}
		}
	}

	private static boolean startServices() {
		switch (ModeManager.getMode()) {
			case SINGLE_SERVER -> {
				String secret = CryptUtils.generateRandomString(32);
				serverInstance = new ServerDMCC("127.0.0.1", 0, secret);
				int port = serverInstance.start();
				if (port < 0) return false;
				// A new ephemeral port on reload still leads to the same internal hub.
				clientInstance = new ClientDMCC("127.0.0.1", port, "Internal", secret, "single_server/Internal");
				return clientInstance.start();
			}
			case MULTI_SERVER_CLIENT -> {
				clientInstance = new ClientDMCC(ConfigManager.getString("multi_server.connection.host"),
						ConfigManager.getInt("multi_server.connection.port"), ConfigManager.getString("multi_server.server_name"),
						ConfigManager.getString("multi_server.connection.shared_secret"));
				return clientInstance.start();
			}
			case STANDALONE -> {
				serverInstance = new ServerDMCC(ConfigManager.getString("multi_server.connection.host"),
						ConfigManager.getInt("multi_server.connection.port"), ConfigManager.getString("multi_server.connection.shared_secret"));
				return serverInstance.start() >= 0;
			}
			default -> {
				return false;
			}
		}
	}

	private static boolean stop(boolean forReload) {
		CommandManager.pause();
		boolean success = closeServices(forReload);
		if (!success && (forReload || !IS_MINECRAFT_ENV)) {
			// Keep local recovery commands available so an unsaved binding can be retried.
			CommandManager.initialize(false);
		} else if (!forReload) {
			CommandManager.shutdown();
		}
		if (success) LOGGER.info(I18nManager.getDmccTranslation("main.shutdown.success"));
		else LOGGER.error(I18nManager.getDmccTranslation("main.shutdown.failed"));
		return success;
	}

	private static boolean closeServices(boolean forReload) {
		boolean success;
		boolean saved;
		try {
			success = stopWorkers(forReload);
		} finally {
			// A failed flush retains the snapshot for the next shutdown attempt, even without a hub.
			saved = LinkedAccountManager.shutdown();
		}
		return success && saved;
	}

	private static boolean stopWorkers(boolean forReload) {
		boolean success = close(UpdateCheckManager::shutdown);
		success &= close(OpSyncManager::shutdown);
		success &= close(NetworkManager::clear);
		if (!forReload && serverInstance != null) {
			success &= close(ChannelUpdateManager::updateOfflineForStandaloneShutdownAndWait);
		}
		if (clientInstance != null) {
			success &= close(() -> clientInstance.shutdown(forReload));
			clientInstance = null;
		}
		success &= close(ChatSession::clear);
		if (serverInstance != null) {
			success &= close(serverInstance::shutdown);
			serverInstance = null;
		}
		success &= close(VerificationCodeManager::clear);
		// The shared HTTP dispatcher and game listeners survive reloads.
		success &= close(() -> OK_HTTP_CLIENT.connectionPool().evictAll());
		return success;
	}

	private static boolean close(Runnable step) {
		try {
			step.run();
			return true;
		} catch (RuntimeException e) {
			LOGGER.error(I18nManager.getDmccTranslation("main.shutdown.failed"), e);
			return false;
		}
	}

	private static void printBanner() {
		String versionString = "%-43s".formatted(Constants.VERSION_DISPLAY);
		LOGGER.info("┌─────────────────────────────────────────────────────────────────────────────────┐");
		LOGGER.info("│  ____  _                       _       __  __  ____       ____ _           _    │");
		LOGGER.info("│ |  _ \\(_)___  ___ ___  _ __ __| |     |  \\/  |/ ___|     / ___| |__   __ _| |_  │");
		LOGGER.info("│ | | | | / __|/ __/ _ \\| '__/ _` |_____| |\\/| | |   _____| |   | '_ \\ / _` | __| │");
		LOGGER.info("│ | |_| | \\__ \\ (_| (_) | | | (_| |_____| |  | | |__|_____| |___| | | | (_| | |_  │");
		LOGGER.info("│ |____/|_|___/\\___\\___/|_|  \\__,_|     |_|  |_|\\____|     \\____|_| |_|\\__,_|\\__| │");
		LOGGER.info("│                                                                                 │");
		LOGGER.info("│ Discord-MC-Chat (DMCC) by Xujiayao                               Documentation: │");
		LOGGER.info("│ Version: {} https://dmcc.xujiayao.com/ │", versionString);
		LOGGER.info("└─────────────────────────────────────────────────────────────────────────────────┘");
		LOGGER.info(I18nManager.getDmccTranslation(IS_MINECRAFT_ENV ? "main.init.info_minecraft_env" : "main.init.info_standalone_env"));
	}
}
