package com.xujiayao.discord_mc_chat.commands.impl;

import com.xujiayao.discord_mc_chat.BuildInfo;
import com.xujiayao.discord_mc_chat.Constants;
import com.xujiayao.discord_mc_chat.client.ClientDMCC;
import com.xujiayao.discord_mc_chat.commands.Command;
import com.xujiayao.discord_mc_chat.commands.CommandSender;
import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager.ClientInfo;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Info.ResponsePacket;
import com.xujiayao.discord_mc_chat.server.discord.DiscordManager;
import com.xujiayao.discord_mc_chat.server.discord.DiscordManager.DiscordStatusInfo;
import tools.jackson.databind.JsonNode;

import java.lang.management.ManagementFactory;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Info command implementation.
 *
 * @author Xujiayao
 */
public final class InfoCommand implements Command {

	private static final int INFO_REQUEST_TIMEOUT_SECONDS = 3;

	private static String buildServerPart(Map<String, ClientInfo> infoSnapshot) {
		int onlineClients = infoSnapshot.size();
		int totalClients = getConfiguredClientCount();
		if (totalClients == 0) {
			totalClients = onlineClients;
		}

		String clientsInfo;
		if (infoSnapshot.isEmpty()) {
			clientsInfo = "  " + I18nManager.getDmccTranslation("commands.info.server_part.no_clients");
		} else {
			clientsInfo = formatClients(infoSnapshot, Constants.BUILD);
		}

		return I18nManager.getDmccTranslation("commands.info.server_part.base", onlineClients, totalClients, clientsInfo);
	}

	static String formatClients(Map<String, ClientInfo> clients, BuildInfo hub) {
		StringBuilder result = new StringBuilder();
		boolean mismatch = false;
		for (var entry : clients.entrySet().stream().sorted(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER)).toList()) {
			ClientInfo info = entry.getValue();
			boolean different = info.build().differsFrom(hub);
			mismatch |= different;
			String label = "(" + info.build().label() + ")" + (different ? " ⚠" : "");
			result.append("  ").append(buildServerClientInfo(entry.getKey(), label, info.packet()));
		}
		if (mismatch) result.append(I18nManager.getDmccTranslation("commands.info.server_part.build_mismatch"));
		return result.toString();
	}

	private static String buildServerClientInfo(String name, String label, ResponsePacket packet) {
		String playersInfo = buildPlayersInfo(packet);
		long[] uptime = splitSeconds(packet.uptimeSeconds);
		long usedMemoryMiB = toMiB(packet.totalMemory - packet.freeMemory);
		long totalMemoryMiB = toMiB(packet.totalMemory);

		return I18nManager.getDmccTranslation("commands.info.server_part.clients",
				name, label,
				packet.connectionLatencyMillis,
				packet.minecraftVersion,
				packet.onlinePlayerCount,
				packet.maxPlayerCount,
				playersInfo,
				packet.playersEverJoined,
				String.format("%.2f", packet.tps),
				String.format("%.2f", packet.mspt),
				uptime[0], uptime[1], uptime[2], uptime[3],
				usedMemoryMiB, totalMemoryMiB);
	}

	private static String buildClientPart(Map<String, ClientInfo> infoSnapshot, long latencyOverride, boolean clientConnected) {
		ResponsePacket packet = getClientPacket(infoSnapshot);

		String connectionStatus = "DISCONNECTED";
		long connectionLatency = -1;

		if (clientConnected) {
			connectionStatus = "CONNECTED";
			connectionLatency = latencyOverride >= 0 ? latencyOverride : packet.connectionLatencyMillis;
			if (connectionLatency < 0) {
				var client = NetworkManager.getClient();
				connectionLatency = client == null ? -1 : client.getConnectionLatencyMillis();
			}
		}

		String playersInfo = buildPlayersInfo(packet);

		return I18nManager.getDmccTranslation("commands.info.client_part",
				connectionStatus,
				connectionLatency,
				packet.minecraftVersion,
				packet.onlinePlayerCount,
				packet.maxPlayerCount,
				playersInfo,
				packet.playersEverJoined,
				String.format("%.2f", packet.tps),
				String.format("%.2f", packet.mspt));
	}

	private static String buildPlayersInfo(ResponsePacket packet) {
		if (packet.playersAndLatencies == null || packet.playersAndLatencies.isEmpty()) {
			return I18nManager.getDmccTranslation("commands.info.no_players");
		}

		StringBuilder playersBuilder = new StringBuilder();
		packet.playersAndLatencies.forEach((name, latency) -> {
			if (!playersBuilder.isEmpty()) {
				playersBuilder.append("\n");
			}
			playersBuilder.append(I18nManager.getDmccTranslation("commands.info.players", latency, name));
		});

		return playersBuilder.toString();
	}

	private static ResponsePacket getClientPacket(Map<String, ClientInfo> infoSnapshot) {
		String serverName = NetworkManager.getClientServerName();
		ClientInfo info = infoSnapshot.get(serverName);

		if (info == null && !infoSnapshot.isEmpty()) {
			info = infoSnapshot.values().iterator().next();
		}

		return info == null ? NetworkManager.createResponsePacket() : info.packet();
	}

	private static int getConfiguredClientCount() {
		JsonNode serversNode = ConfigManager.getConfigNode("multi_server.servers");
		if (serversNode != null && serversNode.isArray()) {
			return serversNode.size();
		}
		return 0;
	}

	private static long[] splitSeconds(long totalSeconds) {
		long days = totalSeconds / 86400;
		long hours = (totalSeconds % 86400) / 3600;
		long minutes = (totalSeconds % 3600) / 60;
		long seconds = totalSeconds % 60;

		return new long[]{days, hours, minutes, seconds};
	}

	private static long toMiB(long bytes) {
		return bytes / (1024L * 1024L);
	}

	@Override
	public String name() {
		return "info";
	}

	@Override
	public CommandArgument[] args() {
		return new CommandArgument[0];
	}

	@Override
	public String description() {
		return I18nManager.getDmccTranslation("commands.info.description");
	}

	@Override
	public void execute(CommandSender sender, String... args) {
		CompletableFuture<Map<String, ClientInfo>> infoFuture =
				CompletableFuture.supplyAsync(() -> NetworkManager.requestClientInfo(INFO_REQUEST_TIMEOUT_SECONDS));

		CompletableFuture<DiscordStatusInfo> discordFuture = null;
		if (!"multi_server_client".equals(ModeManager.getMode())) {
			discordFuture = CompletableFuture.supplyAsync(DiscordManager::getStatusInfo);
		}

		ClientDMCC client = NetworkManager.getClient();
		boolean clientConnected = client != null && client.isConnected();

		CompletableFuture<Long> latencyFuture = null;
		if (clientConnected) {
			long timeoutMillis = TimeUnit.SECONDS.toMillis(INFO_REQUEST_TIMEOUT_SECONDS);
			latencyFuture = CompletableFuture.supplyAsync(() -> client.requestLatencySample(timeoutMillis));
		}

		Map<String, ClientInfo> infoSnapshot = infoFuture.join();
		DiscordStatusInfo statusInfo = discordFuture == null ? null : discordFuture.join();
		long latencyOverride = latencyFuture == null ? -1 : latencyFuture.join();

		StringBuilder builder = new StringBuilder();

		// Common part
		long uptimeSeconds = TimeUnit.MILLISECONDS.toSeconds(ManagementFactory.getRuntimeMXBean().getUptime());
		long[] uptime = splitSeconds(uptimeSeconds);

		long totalMemoryMiB = toMiB(Runtime.getRuntime().totalMemory());
		long usedMemoryMiB = toMiB(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());

		builder.append(I18nManager.getDmccTranslation("commands.info.common_part",
				Constants.VERSION_DISPLAY,
				ModeManager.getMode(),
				uptime[0], uptime[1], uptime[2], uptime[3],
				usedMemoryMiB, totalMemoryMiB));

		// Discord part
		if (statusInfo != null) {
			builder.append("\n");
			builder.append(I18nManager.getDmccTranslation("commands.info.discord_part",
					statusInfo.status(),
					statusInfo.tag(),
					statusInfo.gatewayPingMillis(),
					statusInfo.restPingMillis()));
		}

		// Server/client part
		builder.append("\n");
		if (ModeManager.getMode().equals("standalone")) {
			builder.append(buildServerPart(infoSnapshot));
		} else {
			builder.append(buildClientPart(infoSnapshot, latencyOverride, clientConnected));
		}

		sender.reply(builder.toString());
	}
}
