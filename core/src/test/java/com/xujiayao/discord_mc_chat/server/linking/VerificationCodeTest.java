package com.xujiayao.discord_mc_chat.server.linking;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies that refreshing and consuming a binding code preserve both indexes.
 *
 * @author Xujiayao
 */
class VerificationCodeTest {
	@AfterEach
	void reset() {
		VerificationCodeManager.clear();
	}

	@Test
	void refreshKeepsCodeAndUpdatesName() {
		String code = VerificationCodeManager.generateOrRefreshCode("first", "Before");
		assertEquals(code, VerificationCodeManager.generateOrRefreshCode("first", "After"));
		String other = VerificationCodeManager.generateOrRefreshCode("second", "Other");
		assertNotEquals(code, other);
		var pending = VerificationCodeManager.consumeCode(code.toLowerCase(Locale.ROOT));
		assertEquals("first", pending.minecraftUuid());
		assertEquals("After", pending.playerName());
		assertNull(VerificationCodeManager.consumeCode(code));
		VerificationCodeManager.clear();
		assertNull(VerificationCodeManager.consumeCode(other));
	}

	@Test
	void concurrentConsumersHaveOneWinner() throws Exception {
		String code = VerificationCodeManager.generateOrRefreshCode("first", "Name");
		try (var executor = Executors.newFixedThreadPool(8)) {
			var release = new CountDownLatch(1);
			var attempts = new ArrayList<Future<Boolean>>();
			for (int i = 0; i < 32; i++) {
				attempts.add(executor.submit(() -> {
					release.await();
					return VerificationCodeManager.consumeCode(code) != null;
				}));
			}
			release.countDown();
			int winners = 0;
			for (var f : attempts) if (f.get(3, TimeUnit.SECONDS)) winners++;
			assertEquals(1, winners);
		}
	}
}
