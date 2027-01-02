package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.packets.Packet;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Connects a game server to the hub and owns its outbound queue generation.
 *
 * @author Xujiayao
 */
public final class ClientDMCC {
	private final String host;
	private final int port;
	private final String serverName;
	private final String sharedSecret;
	private final long generation;
	// Written by the startup thread in start() and read from Netty event loops, the command executor
	// and Discord threads (sendPacket, isConnected, latency sampling).
	private volatile NettyClient nettyClient;

	/**
	 * @param serverName Logical client/server name used in DMCC protocol.
	 */
	public ClientDMCC(String host, int port, String serverName, String sharedSecret) {
		this(host, port, serverName, sharedSecret, host + ":" + port + "/" + serverName);
	}

	/**
	 * @param serverName  Logical client/server name used in DMCC protocol.
	 * @param identityKey Stable identity of the destination DMCC server. single_server passes a
	 *                    transport-independent key because its loopback port is ephemeral on every reload.
	 */
	public ClientDMCC(String host, int port, String serverName, String sharedSecret, String identityKey) {
		this.host = host;
		this.port = port;
		this.serverName = serverName;
		this.sharedSecret = sharedSecret;

		ConsoleLogTailer.selectDestination(identityKey);
		generation = PendingPacketQueue.onClientIdentity(identityKey);
	}

	/**
	 * Starts the network client and performs initial login.
	 *
	 * @return {@code true} if startup and login succeed; {@code false} otherwise.
	 */
	public boolean start() {
		try (ExecutorService executor = Executors.newSingleThreadExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-Client"))) {
			return executor.submit(() -> {
				nettyClient = new NettyClient(host, port, serverName, sharedSecret, generation);
				boolean success = nettyClient.start();
				if (success) {
					NetworkManager.registerClient(this);
				}
				return success;
			}).get();
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("client.startup_interrupted"), e);
			return false;
		}
	}

	public void shutdown(boolean forReload) {
		try {
			if (nettyClient != null) nettyClient.stop();
		} finally {
			if (forReload) {
				ConsoleLogTailer.pause();
			} else {
				ConsoleLogTailer.stop();
				PendingPacketQueue.discard(generation);
			}
		}
	}

	public void sendPacket(Packet packet) {
		if (nettyClient != null && nettyClient.trySend(packet)) {
			return;
		}

		PendingPacketQueue.enqueue(packet, generation);
	}

	public String getServerName() {
		return serverName;
	}

	public boolean isConnected() {
		return nettyClient != null && nettyClient.isConnected();
	}

	/**
	 * @return Connection latency in milliseconds, or {@code 0} when unavailable.
	 */
	public long getConnectionLatencyMillis() {
		return nettyClient == null ? 0 : nettyClient.getConnectionLatencyMillis();
	}

	/**
	 * @param timeoutMillis Timeout in milliseconds for waiting a sample.
	 * @return Sampled latency in milliseconds, or {@code -1} when unavailable/timed out.
	 */
	public long requestLatencySample(long timeoutMillis) {
		return nettyClient == null ? -1 : nettyClient.requestLatencySample(timeoutMillis);
	}
}
