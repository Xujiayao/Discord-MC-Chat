package com.xujiayao.discord_mc_chat.minecraft.chat;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Tracks one standard player broadcast. Any conflicting observation permanently rejects the attempt.
 *
 * @author Xujiayao
 */
final class BroadcastEvidence {
	/** Progress through the standard player broadcast. */
	private enum Phase { FILTERED, ARMED, PLAYER, ROUTED, LOOP, FINISHED, COMPLETE, INVALID }

	private Phase phase;
	private final Set<UUID> roster = new HashSet<>();
	private final Set<UUID> visited = new HashSet<>();
	private final Set<UUID> delivered = new HashSet<>();
	private UUID pending;

	BroadcastEvidence(boolean passThrough) {
		phase = passThrough ? Phase.FILTERED : Phase.INVALID;
	}

	private void step(Phase from, Phase to) {
		phase = phase == from ? to : Phase.INVALID;
	}

	void reject() { phase = Phase.INVALID; }
	void arm() { step(Phase.FILTERED, Phase.ARMED); }
	boolean decorating() { return phase == Phase.ARMED; }
	void enterPlayer() { step(Phase.ARMED, Phase.PLAYER); }
	void route() { step(Phase.PLAYER, Phase.ROUTED); }
	void expect(UUID id) { if (!roster.add(id)) reject(); }
	void beginLoop() { step(Phase.ROUTED, Phase.LOOP); }
	boolean inLoop() { return phase == Phase.LOOP; }

	void visit(UUID id, boolean acceptsChat) {
		if (!inLoop() || pending != null || !roster.contains(id) || !visited.add(id)) reject();
		if (acceptsChat) pending = id;
	}

	void delivered(UUID id) {
		if (!inLoop() || !id.equals(pending) || !delivered.add(id)) reject();
		pending = null;
	}

	void finish(boolean personalFilters) {
		// A preference can omit a player from iteration, never excuse a failed send to a visited player.
		if (pending != null || delivered.isEmpty() || (!personalFilters && !visited.equals(roster))) reject();
		step(Phase.LOOP, Phase.FINISHED);
	}

	void complete() { step(Phase.FINISHED, Phase.COMPLETE); }

	boolean consume() {
		boolean approved = phase == Phase.COMPLETE;
		reject();
		return approved;
	}
}
