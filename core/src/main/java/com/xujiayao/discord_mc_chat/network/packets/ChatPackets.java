package com.xujiayao.discord_mc_chat.network.packets;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;

import java.io.Serial;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Carries approved public chat, display profiles and live mention notifications.
 *
 * @author Xujiayao
 */
public final class ChatPackets {
	private ChatPackets() {}

	public static final int PROTOCOL = 3;

	/** Sent only after the source server has completed the public player broadcast. */
	public static final class PublicPlayerChat extends Packet {
		@Serial private static final long serialVersionUID = 1L;
		public final UUID id;
		public final String route;
		public final UUID author;
		public final String playerName;
		public final String displayName;
		public final String textures;
		public final String body;
		public final boolean replay;

		public PublicPlayerChat(UUID id, String route, UUID author, String playerName, String displayName, String textures, String body) {
			this(id, route, author, playerName, displayName, textures, body, false);
		}

		private PublicPlayerChat(UUID id, String route, UUID author, String playerName, String displayName, String textures, String body, boolean replay) {
			this.id = Objects.requireNonNull(id);
			this.route = Objects.requireNonNull(route);
			this.author = Objects.requireNonNull(author);
			this.playerName = Objects.requireNonNull(playerName);
			this.displayName = Objects.requireNonNull(displayName);
			this.textures = Objects.requireNonNull(textures);
			this.body = Objects.requireNonNull(body);
			this.replay = replay;
		}

		public PublicPlayerChat asReplay() {
			return replay ? this : new PublicPlayerChat(id, route, author, playerName, displayName, textures, body, true);
		}
	}

	/** When public destinations are off, resolve only potential mentions, never the sentence or skin. */
	public static final class MentionLookup extends Packet {
		@Serial private static final long serialVersionUID = 1L;
		public final UUID id;
		public final String displayName;
		public final List<String> tokens;

		public MentionLookup(UUID id, String displayName, List<String> tokens) {
			this.id = id;
			this.displayName = displayName;
			this.tokens = List.copyOf(tokens);
		}
	}

	/** A live, channel-bound response, never a source chat echo or a replayable event. */
	public static final class SourceMentionNotice extends Packet {
		@Serial private static final long serialVersionUID = 1L;
		public final UUID id;
		public final String text;
		public final String style;
		public final Set<String> recipients;
		public final boolean everyone;

		public SourceMentionNotice(UUID id, String text, String style, Set<String> recipients, boolean everyone) {
			this.id = id;
			this.text = text;
			this.style = style;
			this.recipients = Set.copyOf(recipients);
			this.everyone = everyone;
		}
	}

	/** Refreshes the display dictionary for an existing session. */
	public static final class ProfileUpdate extends Packet {
		@Serial private static final long serialVersionUID = 1L;
		public final LocalRenderProfile profile;

		public ProfileUpdate(LocalRenderProfile profile) {
			this.profile = Objects.requireNonNull(profile);
		}
	}
}
