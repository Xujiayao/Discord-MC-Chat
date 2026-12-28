package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.PublicPlayerChat;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.ConsoleLogBatchPacket;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.MinecraftEventPacket;
import com.xujiayao.discord_mc_chat.network.packets.Packet;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * One bounded FIFO survives a reconnect or reload. Public chat always goes through it, even when
 * connected: a new message must not overtake the replay. Other activity uses it only as a fallback.
 * A write is not a remote receipt; retries preserve the original event ID and never ask for a ping.
 *
 * @author Xujiayao
 */
public final class PendingPacketQueue {
	private static final int MAX_PENDING_PACKETS = 2000;
	private static final int MAX_PACKETS_PER_BATCH = 5;
	private static final long DRAIN_INTERVAL_MILLIS = 250;
	private static final long LIVE_CHAT_NANOS = TimeUnit.SECONDS.toNanos(5);
	private static final long WARN_INTERVAL_MILLIS = TimeUnit.SECONDS.toMillis(60);
	private static final AtomicLong lastQueuedWarnMillis = new AtomicLong();
	private static final AtomicLong lastDroppedWarnMillis = new AtomicLong();
	private static final AtomicLong lastRouteWarnMillis = new AtomicLong();

	// Guard transitions and the head (including any in-flight write) with the same monitor.
	private static final Deque<Entry> queue = new ArrayDeque<>();
	private static long generation;
	private static String identity = "";
	private static String route; // Last confirmed route for this identity, retained while offline.
	private static volatile Channel connecting;
	private static volatile Writer writer;

	private PendingPacketQueue() {}

	/** Called while the network manager has no client, including the gap during a reload. */
	public static boolean enqueue(Packet packet) {
		synchronized (queue) {
			return enqueue(packet, generation);
		}
	}

	static boolean enqueue(Packet packet, long owner) {
		if (!(packet instanceof MinecraftEventPacket || packet instanceof ConsoleLogBatchPacket || packet instanceof PublicPlayerChat)) {
			LOGGER.warn(I18nManager.getDmccTranslation("client.network.send_while_disconnected", packet.getClass().getSimpleName()));
			return false;
		}

		synchronized (queue) {
			if (owner != generation) return false;
			if (packet instanceof PublicPlayerChat chat && (route == null || !route.equals(chat.route))) {
				// Unlike startup events, chat can never be adopted by an as-yet unknown destination.
				warnAtMostOncePerInterval(lastRouteWarnMillis, "client.pending_queue.discarded_route", 1);
				return false;
			}
			if (queue.size() >= MAX_PENDING_PACKETS) {
				queue.removeFirst();
				warnAtMostOncePerInterval(lastDroppedWarnMillis, "client.pending_queue.dropped_full", MAX_PENDING_PACKETS);
			}
			Writer current = writer;
			boolean live = packet instanceof PublicPlayerChat chat && !chat.replay && current != null
					&& current.channel.isActive() && current.channel.isWritable();
			queue.addLast(new Entry(packet, live ? current.session : null, System.nanoTime()));
			if (!live) warnAtMostOncePerInterval(lastQueuedWarnMillis, "client.pending_queue.queued", queue.size());
			if (current != null) current.wake();
			return true;
		}
	}

	static boolean onConnecting(Channel channel, long owner) {
		synchronized (queue) {
			if (owner != generation || identity.isBlank() || connecting != null || !channel.isActive()) return false;
			connecting = channel;
			return true;
		}
	}

	static boolean isCurrent(Channel channel) {
		return channel != null && channel == connecting && channel.isActive();
	}

	static boolean isReady(Channel channel) {
		Writer current = writer;
		return current != null && current.channel == channel && isCurrent(channel);
	}

	/** Only called after authentication and validation of the render profile. */
	static boolean onAuthenticated(Channel channel, String approvedRoute) {
		synchronized (queue) {
			if (!isCurrent(channel) || approvedRoute == null || approvedRoute.isBlank()) return false;
			if (writer != null && approvedRoute.equals(route)) return true;
			int before = queue.size();
			queue.removeIf(e -> e.packet instanceof PublicPlayerChat chat && !approvedRoute.equals(chat.route));
			if (before > queue.size()) {
				LOGGER.warn(I18nManager.getDmccTranslation("client.pending_queue.discarded_route", before - queue.size()));
			}
			route = approvedRoute;
			writer = new Writer(channel);
			writer.wake();
			return true;
		}
	}

	/** An old channel closing late must not invalidate the replacement or start another reconnect. */
	static boolean onConnectionLost(Channel channel) {
		synchronized (queue) {
			if (channel == null || channel != connecting) return false;
			connecting = null;
			writer = null;
			lastQueuedWarnMillis.set(0);
			return true;
		}
	}

	/** Internal loopback uses a stable identity, not its ephemeral port. */
	static long onClientIdentity(String identityKey) {
		String next = identityKey == null ? "" : identityKey;
		synchronized (queue) {
			generation++;
			connecting = null;
			writer = null;
			if (!next.equals(identity)) {
				if (!queue.isEmpty()) {
					if (identity.isEmpty()) {
						LOGGER.info(I18nManager.getDmccTranslation("client.pending_queue.kept_before_identity", queue.size(), summarizeTypes()));
					} else {
						LOGGER.warn(I18nManager.getDmccTranslation("client.pending_queue.discarded_identity_changed",
								identity, next, queue.size(), summarizeTypes()));
						queue.clear();
					}
				}
				identity = next;
				route = null;
			}
			return generation;
		}
	}

	private static String summarizeTypes() {
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (Entry entry : queue) {
			String type = switch (entry.packet) {
				case MinecraftEventPacket event -> event.type.name();
				case ConsoleLogBatchPacket ignored -> "CONSOLE_LOG";
				default -> entry.packet.getClass().getSimpleName();
			};
			counts.merge(type, 1, Integer::sum);
		}
		StringBuilder summary = new StringBuilder();
		counts.forEach((type, count) -> {
			if (!summary.isEmpty()) summary.append(", ");
			summary.append(type).append('×').append(count);
		});
		return summary.toString();
	}

	static void discard(long owner) {
		synchronized (queue) {
			if (generation != owner) return;
			generation++;
			connecting = null;
			writer = null;
			identity = "";
			route = null;
			if (!queue.isEmpty()) {
				LOGGER.info(I18nManager.getDmccTranslation("client.pending_queue.discarded_shutdown", queue.size()));
				queue.clear();
			}
		}
	}

	// The token does not keep a disconnected Channel alive while the queue is offline.
	private record Entry(Packet packet, Object session, long createdNanos) {}

	private static final class Writer {
		private final Channel channel;
		private final Object session = new Object();
		private boolean busy;
		private int remaining;
		private int replayed;
		private long started;

		Writer(Channel channel) {
			this.channel = channel;
		}

		// All scheduling decisions happen under the queue monitor. Never run codecs under it.
		void wake() {
			if (busy || queue.isEmpty()) return;
			busy = true;
			started = System.currentTimeMillis();
			replayed = 0;
			remaining = MAX_PACKETS_PER_BATCH;
			schedule(false);
		}

		private void schedule(boolean delay) {
			try {
				if (delay) {
					remaining = MAX_PACKETS_PER_BATCH;
					channel.eventLoop().schedule(this::drain, DRAIN_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
				} else {
					channel.eventLoop().execute(this::drain);
				}
			} catch (RejectedExecutionException shuttingDown) {
				busy = false; // The head remains available for the next authenticated channel.
			}
		}

		private void drain() {
			Entry head;
			boolean replay;
			synchronized (queue) {
				if (writer != this || !channel.isActive()) return;
				head = queue.peekFirst();
				if (head == null) {
					busy = false;
					lastQueuedWarnMillis.set(0);
					if (replayed > 0) {
						LOGGER.info(I18nManager.getDmccTranslation("client.pending_queue.drained", replayed,
								Math.max(0, System.currentTimeMillis() - started)));
					}
					return;
				}
				replay = head.session != session || System.nanoTime() - head.createdNanos >= LIVE_CHAT_NANOS;
				if (!channel.isWritable() || (replay && remaining == 0)) {
					schedule(true);
					return;
				}
			}

			Packet send = replay && head.packet instanceof PublicPlayerChat chat ? chat.asReplay() : head.packet;
			channel.writeAndFlush(send).addListener((ChannelFuture future) -> {
				synchronized (queue) {
					// Never re-insert an old write after eviction, route replacement or reconnect.
					if (writer != this) return;
					if (queue.peekFirst() == head) {
						queue.removeFirst();
						if (!future.isSuccess()) {
							queue.addFirst(new Entry(head.packet, null, head.createdNanos));
							LOGGER.warn(I18nManager.getDmccTranslation("client.pending_queue.send_failed",
									future.cause() == null ? "" : future.cause().getClass().getSimpleName()));
						}
					}
					if (future.isSuccess() && replay) {
						remaining--;
						replayed++;
					}
					schedule(!future.isSuccess());
				}
			});
		}
	}

	private static void warnAtMostOncePerInterval(AtomicLong lastWarnMillis, String translationKey, Object... args) {
		long now = System.currentTimeMillis();
		long previous = lastWarnMillis.get();
		if (now - previous < WARN_INTERVAL_MILLIS || !lastWarnMillis.compareAndSet(previous, now)) return;
		LOGGER.warn(I18nManager.getDmccTranslation(translationKey, args));
	}
}
