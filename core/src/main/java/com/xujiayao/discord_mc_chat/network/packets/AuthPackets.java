package com.xujiayao.discord_mc_chat.network.packets;

import com.xujiayao.discord_mc_chat.Constants;
import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;

import java.io.Serial;

/**
 * Defines the hub handshake, authentication and login results.
 *
 * @author Xujiayao
 */
public final class AuthPackets {
	private AuthPackets() {
	}

	/**
	 * Sent by client with the calculated hash.
	 */
	public static final class AuthResponsePacket extends Packet {
		/** Digest of the challenge and shared secret. */
		public final String hash;

		public AuthResponsePacket(String hash) {
			this.hash = hash;
		}
	}

	/**
	 * Sent by server to challenge the client.
	 */
	public static final class ChallengePacket extends Packet {
		public final String salt;

		public ChallengePacket(String salt) {
			this.salt = salt;
		}
	}

	/**
	 * Sent by either side to disconnect with a localized reason.
	 */
	public static final class DisconnectPacket extends Packet {
		public final String key;
		public final Object[] args;

		public DisconnectPacket(String key, Object... args) {
			this.key = key;
			this.args = args;
		}
	}

	/**
	 * Sent by client to initiate connection.
	 */
	public static final class HandshakePacket extends Packet {
		@Serial private static final long serialVersionUID = 2L;
		public final int chatProtocol;
		public final String serverName;
		public final String dmccVersion;
		public final String minecraftVersion;
		// Build identity is diagnostic only.
		public final String gitCommit;
		public final boolean gitDirty;

		public HandshakePacket(String serverName, String dmccVersion, String minecraftVersion) {
			this.chatProtocol = ChatPackets.PROTOCOL;
			this.serverName = serverName;
			this.dmccVersion = dmccVersion;
			this.minecraftVersion = minecraftVersion;
			this.gitCommit = Constants.GIT_COMMIT;
			this.gitDirty = Constants.BUILD.dirty();
		}
	}

	/**
	 * Sent by server to confirm authentication success.
	 */
	public static final class LoginSuccessPacket extends Packet {
		@Serial private static final long serialVersionUID = 2L;
		public final int chatProtocol;
		public final String chatRoute;
		public final boolean publishChat;
		public final boolean notifySource;
		public final boolean personalFilters;
		public final LocalRenderProfile profile;
		public final String language;
		public final boolean consoleForwardingEnabled;
		public final boolean requireLinkingEnabled;
		/** Join policy when linking is required: none, freeze or kick. */
		public final String unlinkedPlayerAction;

		public LoginSuccessPacket(String language, String chatRoute, boolean publishChat, boolean notifySource, boolean personalFilters,
								  LocalRenderProfile profile, boolean consoleForwardingEnabled,
								  boolean requireLinkingEnabled, String unlinkedPlayerAction) {
			this.chatProtocol = ChatPackets.PROTOCOL;
			this.chatRoute = chatRoute;
			this.publishChat = publishChat;
			this.notifySource = notifySource;
			this.personalFilters = personalFilters;
			this.profile = profile;
			this.language = language;
			this.consoleForwardingEnabled = consoleForwardingEnabled;
			this.requireLinkingEnabled = requireLinkingEnabled;
			this.unlinkedPlayerAction = unlinkedPlayerAction;
		}
	}
}
