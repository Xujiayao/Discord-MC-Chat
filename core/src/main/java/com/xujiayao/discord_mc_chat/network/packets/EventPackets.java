package com.xujiayao.discord_mc_chat.network.packets;

import com.xujiayao.discord_mc_chat.network.message.TextSegment;

import java.util.List;
import java.util.Map;

/**
 * Carries game events, rendered messages and console log batches.
 *
 * @author Xujiayao
 */
public final class EventPackets {
	private EventPackets() {
	}

	/** A Discord event rendered for Minecraft, with optional reference and notification data. */
	public static final class DiscordRelayPacket extends Packet {
		public final EventType type;
		public final List<TextSegment> segments;
		public List<TextSegment> replySegments;
		public String mentionNotificationText;
		public String mentionNotificationStyle;
		public List<String> mentionedPlayerUuids;
		public boolean mentionEveryone;
		public List<TextSegment> editedMessageSegments;

		public DiscordRelayPacket(EventType type, List<TextSegment> segments) {
			this.type = type;
			this.segments = segments;
		}

		/** Discord event represented by the relay. */
		public enum EventType {
			CHAT,
			COMMAND,
			REACTION,
			EDIT,
			DELETE
		}
	}

	/** A game event or command output with its template values. */
	public static final class MinecraftEventPacket extends Packet {
		public final MessageType type;
		public final Map<String, String> placeholders;

		public MinecraftEventPacket(MessageType type, Map<String, String> placeholders) {
			this.type = type;
			this.placeholders = placeholders;
		}

		/** Game event used to select a route and message template. */
		public enum MessageType {
			SERVER_STARTED,
			SERVER_STOPPING,
			PLAYER_JOIN,
			PLAYER_QUIT,
			PLAYER_COMMAND,
			PLAYER_DIE,
			PLAYER_ADVANCEMENT,
			PLAYER_CHANGE_GAME_MODE,
			SOURCE_SAY,
			SOURCE_TELL_RAW,
			SOURCE_MSG,
			SOURCE_ME
		}
	}

	/** Rendered game output with optional tellraw and notification data. */
	public static final class MinecraftRelayPacket extends Packet {
		public final List<TextSegment> segments;
		// Preserve the original tellraw component and its insertion point for per-client rendering.
		public String componentJson;
		public String componentPlaceholder;
		public String componentText;
		public String mentionNotificationText;
		public String mentionNotificationStyle;
		public List<String> mentionedPlayerUuids;
		public boolean mentionEveryone;

		public MinecraftRelayPacket(List<TextSegment> segments) {
			this.segments = segments;
		}
	}

	/** A batch of console lines from one game server. */
	public static final class ConsoleLogBatchPacket extends Packet {
		public final List<String> lines;

		public ConsoleLogBatchPacket(List<String> lines) {
			this.lines = lines;
		}
	}
}
