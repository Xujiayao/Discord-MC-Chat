package com.xujiayao.discord_mc_chat.minecraft.chat;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BroadcastEvidenceTest {
	private final UUID alice = UUID.randomUUID(), bob = UUID.randomUUID();

	private BroadcastEvidence loop(boolean pass) {
		var evidence = new BroadcastEvidence(pass);
		evidence.arm();
		evidence.enterPlayer();
		evidence.route();
		evidence.expect(alice);
		evidence.expect(bob);
		evidence.beginLoop();
		evidence.visit(alice, true);
		evidence.delivered(alice);
		return evidence;
	}

	private boolean finish(BroadcastEvidence e, boolean personal) {
		e.finish(personal);
		e.complete();
		return e.consume();
	}

	@Test void eachBroadcastCommitsAtMostOnce() {
		for (int i = 0; i < 2; i++) {
			var e = loop(true);
			e.visit(bob, true);
			e.delivered(bob);
			assertTrue(finish(e, false));
			assertFalse(e.consume());
		}
	}

	@Test void receiverPreferenceIsNotAChannelGrant() {
		assertFalse(finish(loop(true), false));
		assertTrue(finish(loop(true), true));
		var hidden = loop(true);
		hidden.visit(bob, false);
		assertTrue(finish(hidden, false));
		var skipped = loop(true);
		skipped.visit(bob, true);
		assertFalse(finish(skipped, true));
	}

	@Test void cancellationDiversionFilteringAndReentryAreFinal() {
		for (boolean personal : new boolean[]{false, true}) {
			var denied = new BroadcastEvidence(true);
			denied.arm();
			denied.enterPlayer();
			denied.complete(); // outer void method returned after cancellation
			assertFalse(denied.consume());
			assertFalse(finish(loop(false), personal));
			var nested = loop(true);
			nested.route();
			assertFalse(finish(nested, personal));
			var early = loop(true);
			early.complete();
			assertFalse(early.consume());
			var late = loop(true);
			late.reject();
			assertFalse(finish(late, personal));
		}
	}
}
