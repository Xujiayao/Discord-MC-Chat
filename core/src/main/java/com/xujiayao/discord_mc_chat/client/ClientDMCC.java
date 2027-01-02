package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.packets.Packet;

/**
 * Connects a game server to the hub and owns its outbound queue generation.
 *
 * @author Xujiayao
 */
public final class ClientDMCC {
	private final NettyClient nettyClient;
	private final String serverName;
	private final long generation;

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
		this.serverName = serverName;

		ConsoleLogTailer.selectDestination(identityKey);
		generation = PendingPacketQueue.onClientIdentity(identityKey);
		nettyClient = new NettyClient(host, port, serverName, sharedSecret, generation);
	}

	/**
	 * Starts the network client and performs initial login.
	 *
	 * @return {@code true} if startup and login succeed; {@code false} otherwise.
	 */
	public boolean start() {
		if (!nettyClient.start()) return false;
		NetworkManager.registerClient(this);
		return true;
	}

	public void shutdown(boolean forReload) {
		try {
			nettyClient.stop();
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
		if (nettyClient.trySend(packet)) {
			return;
		}

		PendingPacketQueue.enqueue(packet, generation);
	}

	public String getServerName() {
		return serverName;
	}

	public boolean isConnected() {
		return nettyClient.isConnected();
	}

	/**
	 * @return Connection latency in milliseconds, or {@code 0} when unavailable.
	 */
	public long getConnectionLatencyMillis() {
		return nettyClient.getConnectionLatencyMillis();
	}

	/**
	 * @param timeoutMillis Timeout in milliseconds for waiting a sample.
	 * @return Sampled latency in milliseconds, or {@code -1} when unavailable/timed out.
	 */
	public long requestLatencySample(long timeoutMillis) {
		return nettyClient.requestLatencySample(timeoutMillis);
	}
}
