package com.xujiayao.discord_mc_chat.minecraft.chat;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class NoticeWindowTest {
	@Test void visibleConnectionsAreFrozenPerEventNotRecoveredByPlayerId() {
		record Connection(UUID player, int generation) {}
		var window = new NoticeWindow<Connection>(() -> 0L);
		var owner = new Object();
		var alice = new Connection(UUID.randomUUID(), 1);
		var bob = new Connection(UUID.randomUUID(), 1);
		var reconnectedBob = new Connection(bob.player(), 2);
		var carol = new Connection(UUID.randomUUID(), 1);
		var visible = new HashSet<>(Set.of(alice, bob));
		var first = UUID.randomUUID();
		var second = UUID.randomUUID();
		window.remember(first, owner, visible);
		visible.remove(bob);
		visible.add(reconnectedBob);
		visible.add(carol);
		window.remember(second, owner, visible);
		assertEquals(Set.of(alice, reconnectedBob, carol), window.take(second, owner));
		assertEquals(Set.of(alice, bob), window.take(first, owner));
		assertTrue(window.take(first, owner).isEmpty());
	}

	@Test void equalButDistinctHubOwnersCannotRedeemEachOthersTickets() {
		record Hub(String name) {}
		var old = new Hub("SMP");
		var current = new Hub("SMP");
		var window = new NoticeWindow<String>(() -> 0L);
		var stale = UUID.randomUUID();
		var fresh = UUID.randomUUID();
		window.remember(stale, old, Set.of("Alice", "Bob"));
		window.remember(fresh, current, Set.of("Carol"));
		assertTrue(window.take(stale, current).isEmpty());
		assertTrue(window.take(stale, old).isEmpty());
		assertEquals(Set.of("Carol"), window.take(fresh, current));
	}

	@Test void capacityEvictsOnlyTheOldestAndExpiryIsPerTicket() {
		var now = new AtomicLong();
		var window = new NoticeWindow<Integer>(now::get);
		var owner = new Object();
		for (int i = 0; i <= 256; i++) {
			now.set(i);
			window.remember(new UUID(0, i), owner, Set.of(i));
		}
		assertTrue(window.take(new UUID(0, 0), owner).isEmpty());
		assertEquals(Set.of(1), window.take(new UUID(0, 1), owner));
		now.set(5_000_000_002L);
		assertTrue(window.take(new UUID(0, 2), owner).isEmpty());
		assertEquals(Set.of(3), window.take(new UUID(0, 3), owner));
		assertEquals(Set.of(256), window.take(new UUID(0, 256), owner));
	}

	@Test void noLateOrDuplicateAlertsAndNoNewRecipients() {
		var now = new AtomicLong();
		var window = new NoticeWindow<Object>(now::get);
		var id = UUID.randomUUID();
		var oldSession = new Object();
		var recipients = new HashSet<>(Set.of(oldSession));
		var owner = new Object();
		window.remember(id, owner, recipients);
		assertTrue(window.take(id, new Object()).isEmpty());
		window.remember(id, owner, recipients);
		recipients.add(new Object());
		now.set(4_999_999_999L);
		assertEquals(Set.of(oldSession), window.take(id, owner));
		assertTrue(window.take(id, owner).isEmpty());
		window.remember(id, owner, recipients);
		now.addAndGet(5_000_000_000L);
		assertTrue(window.take(id, owner).isEmpty());
		window.remember(id, owner, recipients);
		window.clear();
		assertTrue(window.take(id, owner).isEmpty());
	}
}
