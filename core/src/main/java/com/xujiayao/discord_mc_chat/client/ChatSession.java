package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import io.netty.channel.Channel;

import java.util.concurrent.TimeUnit;

/** Published atomically even when login precedes the Minecraft event subscriptions. */
public final class ChatSession {
	private static final long DIRECTORY_LIFETIME = TimeUnit.SECONDS.toNanos(90);
	private static final State EMPTY = new State(null, "", false, false, false, LocalRenderProfile.plain(0), 0);
	private static volatile State state = EMPTY;

	private ChatSession() {}

	public record State(Channel channel, String route, boolean publish, boolean notifySource, boolean personalFilters,
						LocalRenderProfile profile, long updated) {
		public LocalRenderProfile rendering() {
			return System.nanoTime() - updated < DIRECTORY_LIFETIME ? profile : profile.withoutDirectory();
		}

		public boolean live() {
			return channel != null && channel.isActive() && state.channel == channel;
		}
	}

	public static State current() { return state; }

	static synchronized void login(Channel channel, String route, boolean publish, boolean notify, boolean personalFilters, LocalRenderProfile profile) {
		state = new State(channel, route, publish, notify, personalFilters, profile, System.nanoTime());
	}

	static synchronized void update(Channel channel, LocalRenderProfile profile) {
		State s = state;
		if (s.channel == channel) login(channel, s.route, s.publish, s.notifySource, s.personalFilters, profile);
	}

	static synchronized void disconnect(Channel channel) {
		State s = state;
		// The last route is needed for offline queueing, never for live notifications.
		if (s.channel == channel) state = new State(null, s.route, s.publish, false, s.personalFilters, s.profile.withoutDirectory(), 0);
	}

	public static synchronized void clear() { state = EMPTY; }
}
