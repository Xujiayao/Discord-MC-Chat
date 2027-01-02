package com.xujiayao.discord_mc_chat.network;

import com.xujiayao.discord_mc_chat.BuildInfo;
import com.xujiayao.discord_mc_chat.Constants;
import com.xujiayao.discord_mc_chat.client.ClientDMCC;
import com.xujiayao.discord_mc_chat.client.PendingPacketQueue;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets;
import com.xujiayao.discord_mc_chat.network.packets.Packet;
import com.xujiayao.discord_mc_chat.utils.EnvironmentUtils;
import io.netty.channel.Channel;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Routes packets between the hub and its named game-server connections.
 *
 * @author Xujiayao
 */
public final class NetworkManager {

	private static final AtomicReference<ClientDMCC> clientInstance = new AtomicReference<>();

	/** The channel and its connection age share the same registration lifetime. */
	private record Connection(Channel channel, long connectedAtNanos) {}

	private static final Map<String, Connection> clients = new ConcurrentHashMap<>();

	private static final AtomicReference<Supplier<CommandPackets.Info.ResponsePacket>> infoSupplier = new AtomicReference<>();

	private static final SnapshotRequests<ClientInfo> infoRequests = new SnapshotRequests<>();
	private static final SnapshotRequests<List<String>> executeAutoCompleteRequests = new SnapshotRequests<>();
	private static final SnapshotRequests<List<String>> consoleAutoCompleteRequests = new SnapshotRequests<>();

	private NetworkManager() {
	}

	public static void registerClient(ClientDMCC client) {
		clientInstance.set(client);
	}

	public static void registerInfoSupplier(Supplier<CommandPackets.Info.ResponsePacket> supplier) {
		infoSupplier.set(supplier);
	}

	public static void clear() {
		clientInstance.set(null);
		clients.clear();
		infoRequests.clear();
		executeAutoCompleteRequests.clear();
		consoleAutoCompleteRequests.clear();
	}

	/**
	 * Sends a packet to the server. Should be called from client only.
	 *
	 * @param packet The packet to send
	 */
	public static void sendPacketToServer(Packet packet) {
		ClientDMCC client = clientInstance.get();
		if (client != null) {
			client.sendPacket(packet);
		} else {
			// Nothing to send to yet: keep what can be replayed later instead of dropping it without a trace.
			PendingPacketQueue.enqueue(packet);
		}
	}

	/**
	 * Sends a packet to a specific connected client. Should be called from server only.
	 *
	 * @param packet     The packet to send
	 * @param clientName The name of the target client
	 */
	public static void sendPacketToClient(Packet packet, String clientName) {
		Connection client = clients.get(clientName);
		if (client != null) client.channel().writeAndFlush(packet);
	}

	/**
	 * Broadcasts a packet to all connected clients. Should be called from server only.
	 *
	 * @param packet The packet to send
	 */
	public static void broadcastToClients(Packet packet) {
		clients.forEach((_, client) -> client.channel().writeAndFlush(packet));
	}

	/**
	 * Broadcasts a packet to all connected clients except the excluded client.
	 * Should be called from server only.
	 *
	 * @param packet             The packet to send
	 * @param excludedClientName The client name to exclude
	 */
	public static void broadcastToClientsExcept(Packet packet, String excludedClientName) {
		clients.forEach((name, client) -> {
			if (!name.equals(excludedClientName)) {
				client.channel().writeAndFlush(packet);
			}
		});
	}

	/** Capture the actual live connections before asynchronous processing, not just reusable server names. */
	public static List<Channel> chatDestinations(String source) {
		return clients.entrySet().stream().filter(entry -> !entry.getKey().equals(source))
				.map(entry -> entry.getValue().channel()).filter(Channel::isActive).toList();
	}

	public static boolean addClientChannel(Channel channel, String name) {
		return channel.isActive() && clients.putIfAbsent(name, new Connection(channel, System.nanoTime())) == null;
	}

	private static String clientName(Channel channel) {
		for (var entry : clients.entrySet()) {
			if (entry.getValue().channel() == channel) return entry.getKey();
		}
		return null;
	}

	public static boolean removeClientChannel(Channel channel) {
		String name = clientName(channel);
		if (name == null) return false;
		Connection client = clients.get(name);
		if (client == null || client.channel() != channel || !clients.remove(name, client)) return false;

		infoRequests.disconnect(channel);
		executeAutoCompleteRequests.disconnect(channel);
		consoleAutoCompleteRequests.disconnect(channel);
		return true;
	}

	public static boolean isCurrent(String name, Channel channel) {
		Connection client = clients.get(name);
		return client != null && client.channel() == channel && channel.isActive();
	}

	public static List<String> getConnectedClientNames() {
		return new ArrayList<>(clients.keySet());
	}

	public static boolean isClientConnected(String clientName) {
		return clients.containsKey(clientName);
	}

	/**
	 * Gets the age of the current client connection in seconds.
	 *
	 * @param clientName The client name to check.
	 * @return The connection age in seconds, or Long.MAX_VALUE if the client is unknown.
	 */
	public static long getClientConnectionAgeSeconds(String clientName) {
		Connection connection = clients.get(clientName);
		return connection == null ? Long.MAX_VALUE : TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - connection.connectedAtNanos());
	}

	public static String getRemoteAddress(Channel channel) {
		// Read the address once: a closed channel reports none at all, which used to throw here
		SocketAddress remoteAddress = channel.remoteAddress();
		if (remoteAddress instanceof InetSocketAddress addr) {
			return addr.getAddress().getHostAddress() + ":" + addr.getPort();
		}
		return remoteAddress != null ? remoteAddress.toString() : "unknown";
	}

	/** Hub-local only: pair each response with its own connection, not a later lookup by name. */
	public record ClientInfo(CommandPackets.Info.ResponsePacket packet, BuildInfo build) {}

	public static void cacheInfoResponse(Channel channel, BuildInfo build, CommandPackets.Info.ResponsePacket packet) {
		infoRequests.receive(channel, packet.requestId, (name, elapsed) ->
				new ClientInfo(new CommandPackets.Info.ResponsePacket(packet.requestId, name, elapsed, packet), build));
	}

	public static Map<String, CommandPackets.Info.ResponsePacket> requestInfoSnapshot(int timeoutSeconds) {
		var packets = new LinkedHashMap<String, CommandPackets.Info.ResponsePacket>();
		requestClientInfo(timeoutSeconds).forEach((name, info) -> packets.put(name, info.packet()));
		return packets;
	}

	public static Map<String, ClientInfo> requestClientInfo(int timeoutSeconds) {
		Map<String, CompletableFuture<ClientInfo>> replies = new LinkedHashMap<>();
		clients.forEach((name, connection) -> replies.put(name,
				infoRequests.send(name, connection.channel(), CommandPackets.Info.RequestPacket::new, timeoutSeconds)));
		if (replies.isEmpty() && clientInstance.get() != null) {
			var local = createResponsePacket();
			return Map.of(local.serverName, new ClientInfo(local, Constants.BUILD));
		}
		try {
			return SnapshotRequests.collect(replies).get();
		} catch (InterruptedException interrupted) {
			replies.values().forEach(reply -> reply.complete(null));
			Thread.currentThread().interrupt();
			return Map.of();
		} catch (ExecutionException failure) {
			throw new IllegalStateException(failure.getCause());
		}
	}

	public static CommandPackets.Info.ResponsePacket createResponsePacket() {
		Supplier<CommandPackets.Info.ResponsePacket> supplier = infoSupplier.get();
		CommandPackets.Info.ResponsePacket packet = supplier != null ? supplier.get() : null;

		if (packet == null) {
			Runtime runtime = Runtime.getRuntime();
			return new CommandPackets.Info.ResponsePacket(
					getClientServerName(),
					-1,
					defaultMinecraftVersion(),
					0,
					0,
					Map.of(),
					0,
					0,
					0,
					0,
					runtime.totalMemory(),
					runtime.freeMemory()
			);
		}

		// The supplier's own instance is never filled in afterwards: a packet that needs defaults is replaced
		// by one that already carries every value, so no thread can observe a half-updated packet
		boolean serverNameMissing = packet.serverName == null || packet.serverName.isBlank();
		boolean minecraftVersionMissing = packet.minecraftVersion == null || packet.minecraftVersion.isBlank();
		if (!serverNameMissing && !minecraftVersionMissing) {
			return packet;
		}

		return new CommandPackets.Info.ResponsePacket(
				serverNameMissing ? getClientServerName() : packet.serverName,
				packet.connectionLatencyMillis,
				minecraftVersionMissing ? defaultMinecraftVersion() : packet.minecraftVersion,
				packet.onlinePlayerCount,
				packet.maxPlayerCount,
				packet.playersAndLatencies,
				packet.playersEverJoined,
				packet.tps,
				packet.mspt,
				packet.uptimeSeconds,
				packet.totalMemory,
				packet.freeMemory
		);
	}

	private static String defaultMinecraftVersion() {
		return EnvironmentUtils.isMinecraftEnvironment()
				? EnvironmentUtils.getMinecraftVersion()
				: "unknown";
	}

	public static void cacheExecuteAutoCompleteResponse(Channel channel, CommandPackets.Execute.AutoCompleteResponsePacket packet) {
		executeAutoCompleteRequests.receive(channel, packet.requestId, (_, _) -> packet.suggestions);
	}

	public static void cacheConsoleAutoCompleteResponse(Channel channel, CommandPackets.Console.AutoCompleteResponsePacket packet) {
		consoleAutoCompleteRequests.receive(channel, packet.requestId, (_, _) -> packet.suggestions);
	}

	public static CompletableFuture<Map<String, List<String>>> requestAutoComplete(String input, boolean console,
	                                                                            Map<String, Integer> targetLevels, int timeoutSeconds) {
		Map<String, CompletableFuture<List<String>>> replies = new LinkedHashMap<>();
		var requests = console ? consoleAutoCompleteRequests : executeAutoCompleteRequests;
		targetLevels.forEach((name, level) -> {
			Connection client = clients.get(name);
			if (client == null) return;
			replies.put(name, requests.send(name, client.channel(), id -> console
					? new CommandPackets.Console.AutoCompleteRequestPacket(id, input, level)
					: new CommandPackets.Execute.AutoCompleteRequestPacket(id, input, level), timeoutSeconds));
		});
		return SnapshotRequests.collect(replies);
	}

	// ===== Client Accessors =====

	public static ClientDMCC getClient() {
		return clientInstance.get();
	}

	public static String getClientServerName() {
		ClientDMCC client = clientInstance.get();
		if (client == null) {
			return "unknown";
		}
		return client.getServerName();
	}
}
