package com.xujiayao.discord_mc_chat.minecraft.chat;

import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Keeps short-lived, single-use notification tickets bound to the original recipient connections.
 *
 * @author Xujiayao
 */
final class NoticeWindow<T> {
	private static final long TTL = TimeUnit.SECONDS.toNanos(5);
	private static final int LIMIT = 256;
	private final LongSupplier clock;
	private final LinkedHashMap<UUID, Ticket<T>> waiting = new LinkedHashMap<>();
	/** A session's original recipient set and publication time. */
	private record Ticket<T>(long start, Object owner, Set<T> visible) {}

	NoticeWindow(LongSupplier clock) { this.clock = clock; }

	void remember(UUID id, Object owner, Set<T> visible) {
		long now = clock.getAsLong();
		while (!waiting.isEmpty() && (waiting.size() >= LIMIT || now - waiting.firstEntry().getValue().start >= TTL)) {
			waiting.pollFirstEntry();
		}
		waiting.put(id, new Ticket<>(now, owner, Set.copyOf(visible)));
	}

	Set<T> take(UUID id, Object owner) {
		Ticket<T> ticket = waiting.remove(id);
		return ticket != null && owner == ticket.owner && clock.getAsLong() - ticket.start < TTL ? ticket.visible : Set.of();
	}

	void clear() { waiting.clear(); }
}
