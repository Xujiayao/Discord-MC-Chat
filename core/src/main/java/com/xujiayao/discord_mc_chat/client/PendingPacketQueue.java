package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.ConsoleLogBatchPacket;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.MinecraftEventPacket;
import com.xujiayao.discord_mc_chat.network.packets.Packet;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Buffers relay packets that could not be written while the DMCC server was unreachable, and replays them in
 * order after the next successful login.
 * <p>
 * The buffer is static on purpose: {@code NettyClient} and {@code ClientHandler} are recreated by every
 * {@code /dmcc reload}, and surviving that recreation is the point of this class - the same reason
 * {@code ConsoleLogTailer} keeps its pending lines in a static field. Only packets that describe Minecraft
 * activity are buffered; requests, responses and handshake traffic must never be replayed late.
 * <p>
 * The replay writes one packet at a time and paces itself per batch, so catching up after an outage cannot
 * flood Discord's REST buckets. A write that fails is put back at the head of the buffer, which keeps the
 * replay in order.
 *
 * @author Xujiayao
 */
public final class PendingPacketQueue {

	// Upper bound for the buffer, so a long outage cannot exhaust the heap.
	private static final int MAX_PENDING_PACKETS = 2000;
	// Replay pacing: at most MAX_PACKETS_PER_BATCH packets every DRAIN_INTERVAL_MILLIS.
	private static final int MAX_PACKETS_PER_BATCH = 5;
	private static final long DRAIN_INTERVAL_MILLIS = 250;
	// Queue-state warnings (buffered, queue full) are collapsed to at most one per interval.
	private static final long WARN_INTERVAL_MILLIS = TimeUnit.SECONDS.toMillis(60);

	private static final Deque<Entry> queue = new ArrayDeque<>();
	private static final AtomicLong lastQueuedWarnMillis = new AtomicLong(0);
	private static final AtomicLong lastDroppedWarnMillis = new AtomicLong(0);
	// A client generation changes on reload even when the destination is the same. The channel
	// changes on every reconnect. Only an authenticated channel with a valid profile is ready.
	private static long generation;
	private static volatile Channel connecting;
	private static String route;
	// Guarded by queue: replay counters for the drain currently in progress.
	private static int drainedSinceLogin;
	private static long drainStartedAtMillis;
	private static volatile Channel drainChannel;
	private static volatile String identity = "";

	private PendingPacketQueue() {
	}

	/**
	 * Buffers a packet that could not be sent, so it can be replayed after the next successful login. Packets
	 * that must not be replayed late are dropped with the usual warning instead.
	 *
	 * @param packet The packet that could not be sent.
	 * @return {@code true} if the packet was buffered, {@code false} if it was dropped.
	 */
	public static boolean enqueue(Packet packet) {
		synchronized (queue) {
			return enqueue(packet, generation);
		}
	}

	static boolean enqueue(Packet packet, long owner) {
		// Losing a relay packet on a disconnect means losing a chat line, a join/quit notice or a console
		// batch forever, so those are kept. Requests and responses carry a caller that is already timing out
		// or a state that is stale by now, so they keep the old "drop and warn" behaviour.
		if (!(packet instanceof MinecraftEventPacket) && !(packet instanceof ConsoleLogBatchPacket)) {
			LOGGER.warn(I18nManager.getDmccTranslation("client.network.send_while_disconnected", packet.getClass().getSimpleName()));
			return false;
		}

		synchronized (queue) {
			if (owner != generation) return false;
			if (queue.size() >= MAX_PENDING_PACKETS) {
				queue.removeFirst();
				warnAtMostOncePerInterval(lastDroppedWarnMillis, "client.pending_queue.dropped_full", MAX_PENDING_PACKETS);
			}
			queue.addLast(new Entry(packet));
			warnAtMostOncePerInterval(lastQueuedWarnMillis, "client.pending_queue.queued", queue.size());
		}

		return true;
	}

	static boolean onConnecting(Channel channel, long owner) {
		synchronized (queue) {
			if (owner != generation || connecting != null || !channel.isActive()) return false;
			connecting = channel;
			return true;
		}
	}

	static boolean isCurrent(Channel channel) {
		return channel != null && channel == connecting && channel.isActive();
	}

	static boolean isReady(Channel channel) {
		return isCurrent(channel) && channel == drainChannel;
	}

	/** Only called once authentication and the rendering profile have both succeeded. */
	static boolean onAuthenticated(Channel channel, String approvedRoute) {
		synchronized (queue) {
			if (!isCurrent(channel) || approvedRoute == null || approvedRoute.isBlank()) return false;
			if (channel == drainChannel && approvedRoute.equals(route)) return true;
			route = approvedRoute;
			drainChannel = channel;
			drainStartedAtMillis = System.currentTimeMillis();
		}

		channel.eventLoop().execute(() -> drainBatch(channel, MAX_PACKETS_PER_BATCH));
		return true;
	}

	/**
	 * Marks the current connection as gone. The buffer itself is kept for the next connection.
	 */
	static boolean onConnectionLost(Channel channel) {
		synchronized (queue) {
			if (channel != connecting) return false;
			connecting = drainChannel = null;
			lastQueuedWarnMillis.set(0);
			return true;
		}
	}

	/**
	 * Adopts the identity of the DMCC server this client is configured to talk to.
	 * <p>
	 * The first identity is not an address change: before it existed there was no other DMCC server that the
	 * buffered packets could belong to, so the buffer is kept and replayed after login. A later change means
	 * the client was pointed at a different DMCC server/name, and replaying the old events there would
	 * misattribute them, so those packets are dropped and reported with their types.
	 *
	 * @param identityKey Stable identity of the destination DMCC server; {@code single_server} passes a
	 *                    transport-independent key because its loopback port is ephemeral on every reload.
	 */
	static long onClientIdentity(String identityKey) {
		String next = identityKey == null ? "" : identityKey;
		String previous;
		int dropped = 0;
		int kept = 0;
		String summary = "";
		long owner;

		synchronized (queue) {
			owner = ++generation;
			connecting = drainChannel = null;
			previous = identity;
			if (next.equals(previous)) {
				return owner;
			}
			identity = next;
			route = null;

			if (previous.isEmpty()) {
				kept = queue.size();
				if (kept > 0) {
					summary = summarizeTypes();
				}
			} else {
				dropped = queue.size();
				if (dropped > 0) {
					summary = summarizeTypes();
					queue.clear();
					drainedSinceLogin = 0;
					drainStartedAtMillis = 0;
				}
			}
		}

		if (kept > 0) {
			LOGGER.info(I18nManager.getDmccTranslation("client.pending_queue.kept_before_identity", kept, summary));
		} else if (dropped > 0) {
			LOGGER.warn(I18nManager.getDmccTranslation("client.pending_queue.discarded_identity_changed",
					previous, next, dropped, summary));
		}
		return owner;
	}

	/**
	 * Summarizes the buffered packets by type for diagnostics. The caller must hold the queue monitor.
	 */
	private static String summarizeTypes() {
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (Entry entry : queue) {
			counts.merge(describePacket(entry.packet), 1, Integer::sum);
		}

		StringBuilder summary = new StringBuilder();
		counts.forEach((type, count) -> {
			if (!summary.isEmpty()) {
				summary.append(", ");
			}
			summary.append(type).append('×').append(count);
		});
		return summary.toString();
	}

	private static String describePacket(Packet packet) {
		if (packet instanceof MinecraftEventPacket event) {
			return event.type.name();
		}
		if (packet instanceof ConsoleLogBatchPacket) {
			return "CONSOLE_LOG";
		}
		return packet.getClass().getSimpleName();
	}

	/**
	 * Drops the buffer because the client is shutting down for good, not as part of a reload.
	 */
	static void discard(long owner) {
		int dropped;
		synchronized (queue) {
			if (generation != owner) return;
			generation++;
			connecting = drainChannel = null;
			identity = "";
			route = null;
			dropped = clear();
		}
		if (dropped > 0) {
			LOGGER.info(I18nManager.getDmccTranslation("client.pending_queue.discarded_shutdown", dropped));
		}
	}

	private static int clear() {
		synchronized (queue) {
			int dropped = queue.size();
			queue.clear();
			drainedSinceLogin = 0;
			drainStartedAtMillis = 0;
			return dropped;
		}
	}

	private static void drainBatch(Channel channel, int remaining) {
		// A reload or a reconnect replaces the channel, and the old drain must not touch the new one.
		if (channel != drainChannel || !channel.isActive()) {
			return;
		}

		if (!channel.isWritable()) {
			channel.eventLoop().schedule(() -> drainBatch(channel, remaining), DRAIN_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
			return;
		}

		if (remaining <= 0) {
			// Batch budget spent: wait one interval before the next batch.
			channel.eventLoop().schedule(() -> drainBatch(channel, MAX_PACKETS_PER_BATCH), DRAIN_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
			return;
		}

		Entry entry = pollNext();
		if (entry == null) {
			finishDrain(channel);
			return;
		}

		channel.writeAndFlush(entry.packet).addListener((ChannelFuture future) -> {
			if (!future.isSuccess()) {
				// Back to the head, so the packet stays in front of everything that is still waiting.
				synchronized (queue) {
					queue.addFirst(entry);
				}
				LOGGER.warn(I18nManager.getDmccTranslation("client.pending_queue.send_failed",
						future.cause() == null ? "" : future.cause().getMessage()));
				channel.eventLoop().schedule(() -> drainBatch(channel, MAX_PACKETS_PER_BATCH), DRAIN_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
				return;
			}

			synchronized (queue) {
				drainedSinceLogin++;
			}
			drainBatch(channel, remaining - 1);
		});
	}

	private static Entry pollNext() {
		synchronized (queue) {
			return queue.isEmpty() ? null : queue.removeFirst();
		}
	}

	private static void finishDrain(Channel channel) {
		if (channel != drainChannel) {
			return;
		}

		int drained;
		long elapsedMillis;
		synchronized (queue) {
			drained = drainedSinceLogin;
			elapsedMillis = Math.max(0, System.currentTimeMillis() - drainStartedAtMillis);
			drainedSinceLogin = 0;
		}

		lastQueuedWarnMillis.set(0);
		if (drained > 0) {
			LOGGER.info(I18nManager.getDmccTranslation("client.pending_queue.drained", drained, elapsedMillis));
		}
	}

	private static void warnAtMostOncePerInterval(AtomicLong lastWarnMillis, String translationKey, Object... args) {
		long now = System.currentTimeMillis();
		long previous = lastWarnMillis.get();
		if (now - previous < WARN_INTERVAL_MILLIS || !lastWarnMillis.compareAndSet(previous, now)) {
			return;
		}
		LOGGER.warn(I18nManager.getDmccTranslation(translationKey, args));
	}

	private static final class Entry {
		private final Packet packet;

		private Entry(Packet packet) {
			this.packet = packet;
		}
	}
}
