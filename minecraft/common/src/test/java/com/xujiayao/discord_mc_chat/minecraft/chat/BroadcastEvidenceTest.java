package com.xujiayao.discord_mc_chat.minecraft.chat;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BroadcastEvidenceTest {
	private final UUID alice = UUID.randomUUID(), bob = UUID.randomUUID(), carol = UUID.randomUUID();

	private BroadcastEvidence begin(boolean pass, UUID... roster) {
		var evidence = new BroadcastEvidence(pass);
		evidence.arm();
		evidence.enterPlayer();
		evidence.route();
		for (var id : roster) evidence.expect(id);
		evidence.beginLoop();
		return evidence;
	}

	private void send(BroadcastEvidence evidence, UUID id) {
		evidence.visit(id, true);
		evidence.delivered(id);
	}

	private BroadcastEvidence loop(boolean pass) {
		var evidence = begin(pass, alice, bob);
		send(evidence, alice);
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

	@Test void threePlayerDecisionsDoNotDependOnTraversalOrder() {
		var orders = List.of(List.of(alice, bob, carol), List.of(alice, carol, bob),
				List.of(bob, alice, carol), List.of(bob, carol, alice),
				List.of(carol, alice, bob), List.of(carol, bob, alice));
		for (boolean personal : new boolean[]{false, true}) {
			for (var order : orders) {
				var all = begin(true, alice, bob, carol);
				var hidden = begin(true, alice, bob, carol);
				var omitted = begin(true, alice, bob, carol);
				var missed = begin(true, alice, bob, carol);
				for (var id : order) {
					send(all, id);
					if (id.equals(carol)) {
						hidden.visit(id, false); // Client does not accept ordinary chat.
						missed.visit(id, true); // A send was required but never confirmed.
						// In the omitted case the server removed Carol before iteration.
					} else {
						send(hidden, id);
						send(omitted, id);
						send(missed, id);
					}
				}
				assertTrue(finish(all, personal));
				assertTrue(finish(hidden, personal));
				assertEquals(personal, finish(omitted, personal));
				assertFalse(finish(missed, personal));
			}
		}
	}

	@Test void preferenceCanLeaveOnlyTheAuthorButCannotExcuseZeroDeliveries() {
		for (boolean personal : new boolean[]{false, true}) {
			var mixed = begin(true, alice, bob, carol, UUID.randomUUID());
			send(mixed, bob);
			mixed.visit(carol, false); // Client visibility differs from the fourth player's omission.
			send(mixed, alice);
			assertEquals(personal, finish(mixed, personal));
			var alone = begin(true, alice, bob, carol);
			send(alone, alice);
			assertEquals(personal, finish(alone, personal));
			var hidden = begin(true, alice, bob, carol);
			for (var id : List.of(alice, bob, carol)) hidden.visit(id, false);
			assertFalse(finish(hidden, personal));
			assertFalse(finish(begin(true, alice, bob, carol), personal));
		}
	}

	@Test void duplicateUnknownOrMismatchedRecipientsInvalidateEvenAnOtherwiseCompleteBroadcast() {
		for (boolean personal : new boolean[]{false, true}) {
			var duplicateRoster = begin(true, alice, bob, carol, carol);
			var repeated = begin(true, alice, bob, carol);
			var unknown = begin(true, alice, bob, carol);
			for (var id : List.of(alice, bob, carol)) {
				send(duplicateRoster, id);
				send(repeated, id);
				send(unknown, id);
			}
			repeated.visit(bob, false);
			send(unknown, UUID.randomUUID());
			var swapped = begin(true, alice, bob, carol);
			send(swapped, alice);
			swapped.visit(bob, true);
			swapped.delivered(carol);
			swapped.visit(carol, true);
			swapped.delivered(bob);
			for (var e : List.of(duplicateRoster, repeated, unknown, swapped)) assertFalse(finish(e, personal));
		}
	}

	@Test void laterDeliveriesCannotUndoInitialFilteringOrARecipientVeto() {
		for (boolean personal : new boolean[]{false, true}) {
			var filtered = begin(false, alice, bob, carol);
			var veto = begin(true, alice, bob, carol);
			for (var id : List.of(alice, bob, carol)) {
				send(filtered, id);
				veto.visit(id, true);
				if (id.equals(bob)) veto.reject(); // ChatAttempt detected a divergent or filtered packet.
				veto.delivered(id);
			}
			assertFalse(finish(filtered, personal));
			assertFalse(finish(veto, personal));
		}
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
