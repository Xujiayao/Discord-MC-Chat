package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.PublicPlayerChat;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.MentionLookup;
import io.netty.channel.Channel;

import java.util.concurrent.TimeUnit;

/**
 * Publishes the active connection, route and immutable chat settings as one snapshot.
 *
 * @author Xujiayao
 */
public final class ChatSession {
	private static final long DIRECTORY_LIFETIME = TimeUnit.SECONDS.toNanos(90);
	private static final State EMPTY = new State(new Object(), null, "", false, false, false, LocalRenderProfile.plain(0), 0);
	private static volatile State state = EMPTY;

	private ChatSession() {}

	/** Immutable session snapshot captured by a chat attempt. */
	public record State(Object owner, Channel channel, String route, boolean publish, boolean notifySource, boolean personalFilters,
						LocalRenderProfile profile, long updated) {
		public LocalRenderProfile rendering() {
			return System.nanoTime() - updated < DIRECTORY_LIFETIME ? profile : profile.withoutDirectory();
		}

		public boolean live() {
			return isCurrent() && PendingPacketQueue.isReady(channel);
		}

		public boolean isCurrent() { return owner == state.owner; }
	}

	public static State current() { return state; }

	static synchronized void login(Channel channel, String route, boolean publish, boolean notify, boolean personalFilters, LocalRenderProfile profile) {
		if (PendingPacketQueue.isCurrent(channel)) {
			state = new State(new Object(), channel, route, publish, notify, personalFilters, profile, System.nanoTime());
		}
	}

	static synchronized void update(Channel channel, LocalRenderProfile profile) {
		State s = state;
		if (s.channel == channel) state = new State(s.owner, channel, s.route, s.publish, s.notifySource, s.personalFilters, profile, System.nanoTime());
	}

	static synchronized void disconnect(Channel channel) {
		State s = state;
		// The last route is needed for offline queueing, never for live notifications.
		if (s.channel == channel) state = new State(new Object(), null, s.route, s.publish, false, s.personalFilters, s.profile.withoutDirectory(), 0);
	}

	public static synchronized void submit(State origin, PublicPlayerChat chat) {
		if (!origin.isCurrent() || !origin.publish || !origin.route.equals(chat.route)) return;
		PendingPacketQueue.enqueue(origin.live() ? chat : chat.asReplay());
	}

	public static void lookup(State origin, MentionLookup lookup) {
		if (origin.live() && !origin.publish && origin.notifySource && origin.channel.isWritable() && !lookup.tokens.isEmpty()) {
			origin.channel.writeAndFlush(lookup);
		}
	}

	public static synchronized void clear() { state = EMPTY; }
}
