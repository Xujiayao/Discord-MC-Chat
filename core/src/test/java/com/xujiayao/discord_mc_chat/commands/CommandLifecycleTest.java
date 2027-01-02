package com.xujiayao.discord_mc_chat.commands;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises queue ownership across reloads without launching DMCC.
 *
 * @author Xujiayao
 */
class CommandLifecycleTest {
	@AfterEach void close() {
		CommandManager.shutdown();
	}

	@Test void staleQueueItemsFailAndNewItemsStayOnOneWorker() throws Exception {
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var expiredRan = new AtomicBoolean();
		var resumed = new AtomicBoolean();
		CommandManager.initialize(true);
		var active = CommandManager.executeAndWait(_ -> {
			entered.countDown();
			try {
				assertTrue(release.await(5, TimeUnit.SECONDS));
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
		}, "test");
		assertTrue(entered.await(5, TimeUnit.SECONDS));
		var stale = CommandManager.executeAndWait(_ -> expiredRan.set(true), "test");
		CommandManager.pause();
		assertTrue(CommandManager.executeAndWait(_ -> fail(), "test").isCompletedExceptionally());
		CommandManager.initialize(true);
		var fresh = CommandManager.executeAndWait(_ -> resumed.set(true), "test");
		assertFalse(fresh.isDone());
		release.countDown();
		active.get(5, TimeUnit.SECONDS);
		assertInstanceOf(RejectedExecutionException.class, assertThrows(ExecutionException.class,
				() -> stale.get(5, TimeUnit.SECONDS)).getCause());
		fresh.get(5, TimeUnit.SECONDS);
		assertFalse(expiredRan.get());
		assertTrue(resumed.get());
	}

	@Test void recoveryOffersReloadWhileShutdownRejectsNewCommands() {
		CommandManager.initialize(false);
		assertTrue(CommandManager.getCommands().stream().anyMatch(command -> command.name().equals("reload")));
		assertFalse(CommandManager.getCommands().stream().anyMatch(command -> command.name().equals("console")));
		CommandManager.shutdown();
		assertTrue(CommandManager.getCommands().isEmpty());
		assertTrue(CommandManager.executeAndWait(_ -> fail(), "reload").isCompletedExceptionally());
	}
}
