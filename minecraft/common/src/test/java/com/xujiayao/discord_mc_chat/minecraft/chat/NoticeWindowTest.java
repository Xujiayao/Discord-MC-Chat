package com.xujiayao.discord_mc_chat.minecraft.chat;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class NoticeWindowTest {
	@Test void noLateOrDuplicateAlertsAndNoNewRecipients() {
		var now = new AtomicLong();
		var window = new NoticeWindow<Object>(now::get);
		var id = UUID.randomUUID();
		var oldSession = new Object();
		var recipients = new HashSet<>(Set.of(oldSession));
		window.remember(id, recipients);
		recipients.add(new Object());
		now.set(4_999_999_999L);
		assertEquals(Set.of(oldSession), window.take(id));
		assertTrue(window.take(id).isEmpty());
		window.remember(id, recipients);
		now.addAndGet(5_000_000_000L);
		assertTrue(window.take(id).isEmpty());
		window.remember(id, recipients);
		window.clear();
		assertTrue(window.take(id).isEmpty());
	}
}
