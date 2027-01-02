package com.xujiayao.discord_mc_chat.server.discord;

import net.dv8tion.jda.api.JDA;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises ordered delivery and late completions without starting a Discord connection.
 *
 * @author Xujiayao
 */
class DiscordDeliveryTest {
	private static JDA offline() {
		return (JDA) Proxy.newProxyInstance(JDA.class.getClassLoader(), new Class<?>[]{JDA.class}, (_, method, _) -> {
			throw new AssertionError(method);
		});
	}

	@Test void queueIsBoundedAndDrainsInOrder() throws ReflectiveOperationException, InterruptedException {
		var field = DiscordManager.class.getDeclaredField("jda");
		field.setAccessible(true);
		Object original = field.get(null);
		JDA owner = offline();
		field.set(null, owner);
		var values = new ArrayList<Integer>();
		var entered = new CountDownLatch(1);
		var gate = new CountDownLatch(1);
		Thread caller = Thread.currentThread();
		var worker = new AtomicBoolean();
		try (var delivery = new DiscordDelivery(owner)) {
			try {
				assertTrue(delivery.enqueue(() -> {
					worker.set(Thread.currentThread() != caller);
					entered.countDown();
					await(gate);
				}));
				assertTrue(entered.await(2, TimeUnit.SECONDS));
				assertTrue(worker.get());
				for (int i = 0; i < 256; i++) {
					int value = i;
					assertTrue(delivery.enqueue(() -> values.add(value)));
				}
				assertFalse(delivery.enqueue(() -> values.add(-1)));
			} finally {
				gate.countDown();
			}
		} finally {
			field.set(null, original);
		}
		assertEquals(IntStream.range(0, 256).boxed().toList(), values);
	}

	@Test void lateWorkCannotReachANewSession() throws ReflectiveOperationException {
		var field = DiscordManager.class.getDeclaredField("jda");
		field.setAccessible(true);
		Object original = field.get(null);
		JDA owner = offline();
		field.set(null, owner);
		var gate = new CountDownLatch(1);
		var delivered = new AtomicBoolean();
		try (var delivery = new DiscordDelivery(owner)) {
			try {
				assertTrue(delivery.enqueue(() -> await(gate)));
				assertTrue(delivery.enqueue(() -> delivered.set(true)));
				field.set(null, offline());
				assertFalse(delivery.enqueue(() -> delivered.set(true)));
			} finally {
				gate.countDown();
			}
		} finally {
			field.set(null, original);
		}
		assertFalse(delivered.get());
	}

	private static void await(CountDownLatch gate) {
		try {
			gate.await(5, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	@Test void failedWebhookDoesNotEvictItsReplacement() {
		var cache = new BoundedCache<String, Object>(2, Duration.ofMinutes(5));
		Object first = new Object(), replacement = new Object();
		cache.put("A", first);
		cache.put("A", replacement);
		cache.remove("A", first);
		assertSame(replacement, cache.get("A"));
		cache.put("B", new Object());
		cache.put("C", new Object());
		assertNull(cache.get("A"));
		cache.remove("C", cache.get("C"));
		assertNull(cache.get("C"));
	}
}
