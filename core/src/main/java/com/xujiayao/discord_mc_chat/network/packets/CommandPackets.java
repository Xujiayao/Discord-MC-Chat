package com.xujiayao.discord_mc_chat.network.packets;

import java.util.List;
import java.util.Map;

/**
 * Carries commands, suggestions, status snapshots and account actions between hub and game server.
 *
 * @author Xujiayao
 */
public final class CommandPackets {
	private CommandPackets() {
	}

	/** Minecraft console commands and suggestions. */
	public static final class Console {
		private Console() {
		}

		/** Requests suggestions for one Minecraft input and one server-specific permission level. */
		public static final class AutoCompleteRequestPacket extends Packet {
			public final long requestId;
			public final String input;
			public final int opLevel;

			public AutoCompleteRequestPacket(long requestId, String input, int opLevel) {
				this.requestId = requestId;
				this.input = input;
				this.opLevel = opLevel;
			}
		}

		/** Returns Minecraft command suggestions. */
		public static final class AutoCompleteResponsePacket extends Packet {
			public final long requestId;
			public final List<String> suggestions;

			public AutoCompleteResponsePacket(long requestId, List<String> suggestions) {
				this.requestId = requestId;
				this.suggestions = suggestions;
			}
		}

		/** Runs a Minecraft command with the caller's resolved level. */
		public static final class RequestPacket extends Packet {
			public final String requestId;
			public final int opLevel;
			public final String commandLine;

			public RequestPacket(String requestId, int opLevel, String commandLine) {
				this.requestId = requestId;
				this.opLevel = opLevel;
				this.commandLine = commandLine;
			}
		}

		/** Returns captured console output. */
		public static final class ResponsePacket extends Packet {
			public final String requestId;
			public final String response;

			public ResponsePacket(String requestId, String response) {
				this.requestId = requestId;
				this.response = response;
			}
		}
	}

	/** Remote DMCC commands and suggestions. */
	public static final class Execute {
		private Execute() {
		}

		/** Requests DMCC suggestions at the target server's permission level. */
		public static final class AutoCompleteRequestPacket extends Packet {
			public final long requestId;
			public final String input;
			public final int opLevel;

			public AutoCompleteRequestPacket(long requestId, String input, int opLevel) {
				this.requestId = requestId;
				this.input = input;
				this.opLevel = opLevel;
			}
		}

		/** Returns remote DMCC suggestions. */
		public static final class AutoCompleteResponsePacket extends Packet {
			public final long requestId;
			public final List<String> suggestions;

			public AutoCompleteResponsePacket(long requestId, List<String> suggestions) {
				this.requestId = requestId;
				this.suggestions = suggestions;
			}
		}

		/** Forwards a parsed DMCC command and its arguments. */
		public static final class RequestPacket extends Packet {
			public final String requestId;
			public final int opLevel;
			public final String command;
			public final String[] args;

			public RequestPacket(String requestId, int opLevel, String command, String... args) {
				this.requestId = requestId;
				this.opLevel = opLevel;
				this.command = command;
				this.args = args;
			}
		}

		/** Returns text and an optional file. */
		public static final class ResponsePacket extends Packet {
			public final String requestId;
			public final String response;
			public final byte[] fileData;
			public final String fileName;

			public ResponsePacket(String requestId, String response) {
				this.requestId = requestId;
				this.response = response;
				this.fileData = null;
				this.fileName = null;
			}

			public ResponsePacket(String requestId, String response, byte[] fileData, String fileName) {
				this.requestId = requestId;
				this.response = response;
				this.fileData = fileData;
				this.fileName = fileName;
			}
		}
	}

	/** Version checks delegated to the hub. */
	public static final class Update {
		private Update() {
		}

		/** Requests the latest compatible release. */
		public static final class RequestPacket extends Packet {
			public final String requestId;

			public RequestPacket(String requestId) {
				this.requestId = requestId;
			}
		}

		/** Returns the localized check result. */
		public static final class ResponsePacket extends Packet {
			public final String requestId;
			public final String response;

			public ResponsePacket(String requestId, String response) {
				this.requestId = requestId;
				this.response = response;
			}
		}
	}

	/** Game-server status queries. */
	public static final class Info {
		private Info() {
		}

		/** Identifies the snapshot to which a response belongs. */
		public static final class RequestPacket extends Packet {
			public final long requestId;

			public RequestPacket(long requestId) {
				this.requestId = requestId;
			}
		}

		/** Captures server metrics. The hub supplies the registered server name and observed round-trip time. */
		public static final class ResponsePacket extends Packet {
			public final long requestId;
			public final int onlinePlayerCount;
			public final int maxPlayerCount;
			public final Map<String, Integer> playersAndLatencies;
			public final int playersEverJoined;
			public final double tps;
			public final double mspt;
			public final long uptimeSeconds;
			public final long totalMemory;
			public final long freeMemory;
			public final String serverName;
			public final long connectionLatencyMillis;
			public final String minecraftVersion;

			public ResponsePacket(String serverName, long connectionLatencyMillis, String minecraftVersion,
			                      int onlinePlayerCount, int maxPlayerCount,
			                      Map<String, Integer> playersAndLatencies, int playersEverJoined, double tps, double mspt,
			                      long uptimeSeconds, long totalMemory, long freeMemory) {
				this(0, serverName, connectionLatencyMillis, minecraftVersion, onlinePlayerCount, maxPlayerCount,
						playersAndLatencies, playersEverJoined, tps, mspt, uptimeSeconds, totalMemory, freeMemory);
			}

			private ResponsePacket(long requestId, String serverName, long connectionLatencyMillis, String minecraftVersion,
			                       int onlinePlayerCount, int maxPlayerCount, Map<String, Integer> playersAndLatencies,
			                       int playersEverJoined, double tps, double mspt, long uptimeSeconds, long totalMemory, long freeMemory) {
				this.requestId = requestId;
				this.serverName = serverName;
				this.connectionLatencyMillis = connectionLatencyMillis;
				this.minecraftVersion = minecraftVersion;
				this.onlinePlayerCount = onlinePlayerCount;
				this.maxPlayerCount = maxPlayerCount;
				this.playersAndLatencies = playersAndLatencies;
				this.playersEverJoined = playersEverJoined;
				this.tps = tps;
				this.mspt = mspt;
				this.uptimeSeconds = uptimeSeconds;
				this.totalMemory = totalMemory;
				this.freeMemory = freeMemory;
			}

			public ResponsePacket(long requestId, String serverName, long latencyMillis, ResponsePacket metrics) {
				this(requestId, serverName, latencyMillis, metrics.minecraftVersion, metrics.onlinePlayerCount,
						metrics.maxPlayerCount, metrics.playersAndLatencies, metrics.playersEverJoined, metrics.tps,
						metrics.mspt, metrics.uptimeSeconds, metrics.totalMemory, metrics.freeMemory);
			}
		}
	}

	/** Account linking, login checks and permission updates. */
	public static final class Link {
		private Link() {
		}

		/** Requests account status at login or a player-initiated linking code. */
		public static final class RequestPacket extends Packet {
			public final String minecraftUuid;
			public final String playerName;
			/**
			 * Whether this request is a join-time pre-check.
			 */
			public final boolean joinCheck;

			public RequestPacket(String minecraftUuid, String playerName, boolean joinCheck) {
				this.minecraftUuid = minecraftUuid;
				this.playerName = playerName;
				this.joinCheck = joinCheck;
			}
		}

		/** Returns a link or a verification code to the requesting server. */
		public static final class ResponsePacket extends Packet {
			public final String minecraftUuid;
			/**
			 * Verification code, or empty when already linked.
			 */
			public final String code;
			/**
			 * Whether the player is already linked.
			 */
			public final boolean alreadyLinked;
			/**
			 * Linked Discord display name when already linked.
			 */
			public final String discordName;
			/**
			 * Whether this response answers a join-time pre-check (see {@link RequestPacket#joinCheck}).
			 */
			public final boolean joinCheck;

			public ResponsePacket(String minecraftUuid, String code, boolean alreadyLinked, String discordName, boolean joinCheck) {
				this.minecraftUuid = minecraftUuid;
				this.code = code;
				this.alreadyLinked = alreadyLinked;
				this.discordName = discordName;
				this.joinCheck = joinCheck;
			}
		}

		/**
		 * Broadcast when the linking state of a Minecraft UUID changes.
		 * <p>
		 * The client uses it to release players that are held by the require_linking enforcement.
		 */
		public static final class StatePacket extends Packet {
			public final String minecraftUuid;
			/**
			 * Whether the UUID is linked to a Discord account now.
			 */
			public final boolean linked;

			public StatePacket(String minecraftUuid, boolean linked) {
				this.minecraftUuid = minecraftUuid;
				this.linked = linked;
			}
		}

		/** Applies the desired permission levels to linked accounts. */
		public static final class OpSyncPacket extends Packet {
			/**
			 * Mapping of Minecraft UUID to OP level.
			 */
			public final Map<String, Integer> opLevels;

			public OpSyncPacket(Map<String, Integer> opLevels) {
				this.opLevels = opLevels;
			}
		}
	}

	/** Player-initiated account removal. */
	public static final class Unlink {
		private Unlink() {
		}

		/** Identifies the Minecraft account to unlink. */
		public static final class RequestPacket extends Packet {
			public final String minecraftUuid;
			public final String playerName;

			public RequestPacket(String minecraftUuid, String playerName) {
				this.minecraftUuid = minecraftUuid;
				this.playerName = playerName;
			}
		}

		/** Reports which Discord account was unlinked, if any. */
		public static final class ResponsePacket extends Packet {
			public final String minecraftUuid;
			/**
			 * Whether unlink succeeded.
			 */
			public final boolean success;
			/**
			 * Previously linked Discord display name.
			 */
			public final String discordName;

			public ResponsePacket(String minecraftUuid, boolean success, String discordName) {
				this.minecraftUuid = minecraftUuid;
				this.success = success;
				this.discordName = discordName;
			}
		}
	}
}
