package com.xujiayao.discord_mc_chat.server.discord;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Access-ordered cache with an optional lifetime and synchronized eviction.
 *
 * @author Xujiayao
 */
final class BoundedCache<K, V> {

	private final int maxSize;
	private final long ttlNanos;
	private final Map<K, Entry<V>> entries;

	BoundedCache(int maxSize, Duration ttl) {
		this.maxSize = maxSize;
		this.ttlNanos = ttl == null ? Long.MAX_VALUE : ttl.toNanos();
		this.entries = new LinkedHashMap<>(16, 0.75f, true) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<K, BoundedCache.Entry<V>> eldest) {
				return size() > BoundedCache.this.maxSize;
			}
		};
	}

	synchronized V get(K key) {
		Entry<V> entry = entries.get(key);
		if (entry == null) {
			return null;
		}
		if (System.nanoTime() - entry.storedAtNanos() > ttlNanos) {
			entries.remove(key);
			return null;
		}
		return entry.value();
	}

	synchronized void put(K key, V value) {
		entries.put(key, new Entry<>(value, System.nanoTime()));
	}

	/** Stores only when no live entry exists, so repeated misses cannot extend the first (negative) entry's lifetime. */
	synchronized void putIfAbsent(K key, V value) {
		if (get(key) == null) put(key, value);
	}

	synchronized void remove(K key, V expected) {
		if (get(key) == expected) entries.remove(key);
	}

	synchronized void clear() {
		entries.clear();
	}

	/** Expiry is measured from insertion, independent of access order. */
	private record Entry<V>(V value, long storedAtNanos) {
	}
}
