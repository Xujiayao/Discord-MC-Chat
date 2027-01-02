package com.xujiayao.discord_mc_chat.network;

import com.xujiayao.discord_mc_chat.network.packets.Packet;
import io.netty.channel.Channel;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.LongFunction;

/**
 * Matches snapshot replies to the connection that received each request.
 *
 * @author Xujiayao
 */
final class SnapshotRequests<T> {
	private static final AtomicLong NEXT_ID = new AtomicLong();
	private final Map<Long, Pending<T>> pending = new ConcurrentHashMap<>();

	/** One target in a multi-server query. A null completion omits that target from the result. */
	private record Pending<T>(String name, Channel channel, long start, CompletableFuture<T> reply) {}

	CompletableFuture<T> send(String name, Channel channel, LongFunction<Packet> packet, int timeoutSeconds) {
		long id = NEXT_ID.incrementAndGet();
		var reply = new CompletableFuture<T>();
		pending.put(id, new Pending<>(name, channel, System.nanoTime(), reply));
		reply.whenComplete((_, _) -> pending.remove(id));
		// A disconnect or reload can race the interval between capturing the targets and registering this ID.
		if (!NetworkManager.isCurrent(name, channel)) {
			reply.complete(null);
			return reply;
		}
		try {
			channel.writeAndFlush(packet.apply(id)).addListener(future -> {
				if (!future.isSuccess()) reply.complete(null);
			});
		} catch (RuntimeException e) {
			reply.complete(null);
			throw e;
		}
		return reply.completeOnTimeout(null, timeoutSeconds, TimeUnit.SECONDS);
	}

	void receive(Channel channel, long id, BiFunction<String, Long, T> response) {
		Pending<T> request = pending.get(id);
		if (request == null || channel != request.channel() || !NetworkManager.isCurrent(request.name(), channel)) return;
		long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - request.start());
		request.reply().complete(response.apply(request.name(), elapsed));
	}

	void disconnect(Channel channel) {
		pending.values().forEach(request -> {
			if (request.channel() == channel) request.reply().complete(null);
		});
	}

	void clear() {
		pending.values().forEach(request -> request.reply().complete(null));
	}

	static <T> CompletableFuture<Map<String, T>> collect(Map<String, CompletableFuture<T>> replies) {
		return CompletableFuture.allOf(replies.values().toArray(CompletableFuture[]::new)).thenApply(_ -> {
			Map<String, T> result = new LinkedHashMap<>();
			replies.forEach((name, reply) -> {
				T value = reply.join();
				if (value != null) result.put(name, value);
			});
			return result;
		});
	}
}
