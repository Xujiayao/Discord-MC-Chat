package com.xujiayao.discord_mc_chat.server;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.Mode;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.server.discord.DiscordManager;
import com.xujiayao.discord_mc_chat.server.discord.MsptMonitor;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager;
import com.xujiayao.discord_mc_chat.standalone.StandaloneConsoleForwarder;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Manages the hub's Discord, networking and monitoring services.
 *
 * @author Xujiayao
 */
public final class ServerDMCC {

	private final String host;
	private final String sharedSecret;
	private NettyServer nettyServer;
	private int port;

	/**
	 * @param port Bind port (0 for ephemeral).
	 */
	public ServerDMCC(String host, int port, String sharedSecret) {
		this.host = host;
		this.port = port;
		this.sharedSecret = sharedSecret;
	}

	/**
	 * Blocks until startup is complete.
	 *
	 * @return the port number the server is listening on, or -1 if startup failed
	 */
	public int start() {
		try (ExecutorService executor = Executors.newSingleThreadExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-Server"))) {
			return executor.submit(() -> {
				// Load linked accounts before Discord initialization
				if (!LinkedAccountManager.load()) {
					LOGGER.warn(I18nManager.getDmccTranslation("linking.manager.load_failed"));
					// Non-fatal: continue with empty linked accounts
				}

				if (!DiscordManager.init()) {
					LOGGER.error(I18nManager.getDmccTranslation("server.discord_init_failed"));
					return -1;
				}

				// Register Discord name resolver for LinkedAccountManager log messages
				LinkedAccountManager.setDiscordNameResolver(DiscordManager::resolveDiscordUserName);

				nettyServer = new NettyServer(host, port, sharedSecret);
				port = nettyServer.start();
				MsptMonitor.start();

				if (ModeManager.getMode() == Mode.STANDALONE) {
					StandaloneConsoleForwarder.start();
				}

				return port;
			}).get();
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("server.startup_interrupted"), e);
			return -1;
		}
	}

	public void shutdown() {
		if (ModeManager.getMode() == Mode.STANDALONE) {
			StandaloneConsoleForwarder.shutdown();
		}

		if (nettyServer != null) {
			nettyServer.stop();
		}

		MsptMonitor.shutdown();
		LinkedAccountManager.shutdown();
		DiscordManager.shutdown();
	}
}
