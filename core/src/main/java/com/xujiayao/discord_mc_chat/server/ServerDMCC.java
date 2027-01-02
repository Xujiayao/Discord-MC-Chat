package com.xujiayao.discord_mc_chat.server;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.Mode;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.server.discord.DiscordManager;
import com.xujiayao.discord_mc_chat.server.discord.MsptMonitor;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager;
import com.xujiayao.discord_mc_chat.standalone.StandaloneConsoleForwarder;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Starts and closes the hub services in dependency order.
 *
 * @author Xujiayao
 */
public final class ServerDMCC {
	private final NettyServer nettyServer;

	/** Port zero requests an ephemeral loopback port for single-server mode. */
	public ServerDMCC(String host, int port, String sharedSecret) {
		nettyServer = new NettyServer(host, port, sharedSecret);
	}

	/** Returns the bound port or -1. The lifecycle owner closes partially started services. */
	public int start() {
		// An empty fallback could clear Discord nicknames or overwrite an unreadable binding file.
		if (!LinkedAccountManager.load()) return -1;
		if (!DiscordManager.init()) {
			LOGGER.error(I18nManager.getDmccTranslation("server.discord_init_failed"));
			return -1;
		}
		LinkedAccountManager.setDiscordNameResolver(DiscordManager::resolveDiscordUserName);
		int port = nettyServer.start();
		if (port < 0) return -1;

		MsptMonitor.start();
		if (ModeManager.getMode() == Mode.STANDALONE) StandaloneConsoleForwarder.start();
		return port;
	}

	public void shutdown() {
		RuntimeException failure = null;
		for (Runnable stop : new Runnable[]{StandaloneConsoleForwarder::shutdown, MsptMonitor::shutdown,
				nettyServer::stop, DiscordManager::shutdown}) {
			try {
				stop.run();
			} catch (RuntimeException e) {
				if (failure == null) failure = e;
				else failure.addSuppressed(e);
			}
		}
		if (failure != null) throw failure;
	}
}
