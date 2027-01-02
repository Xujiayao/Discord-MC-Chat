package com.xujiayao.discord_mc_chat.minecraft.linking;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Restricts unlinked players while preserving their pre-freeze invulnerability during normal release.
 *
 * @author Xujiayao
 */
public final class PlayerFreezeManager {

	// The client has to be pulled back, but once per second is enough and keeps the correction
	// packets from turning into a flood of their own
	private static final long CORRECTION_INTERVAL_MILLIS = 1_000L;

	private static final Map<UUID, Anchor> FROZEN = new ConcurrentHashMap<>();

	private PlayerFreezeManager() {
	}

	/**
	 * Freezes a player at their current position; freezing an already frozen player keeps the original
	 * anchor unless they moved to another dimension, which would make the anchor meaningless.
	 */
	public static void freeze(ServerPlayer player) {
		FROZEN.compute(player.getUUID(), (uuid, existing) -> {
			if (existing != null && existing.level == player.level()) {
				return existing;
			}
			// An anchor that is replaced (another dimension) still remembers what invulnerability
			// looked like before DMCC touched it
			Anchor anchor = new Anchor(player, existing != null ? existing.wasInvulnerable : player.isPermanentlyInvulnerable());
			player.setPermanentlyInvulnerable(true);
			return anchor;
		});
	}

	/**
	 * Releases a player and puts their invulnerability back the way it was before they were frozen.
	 */
	public static void unfreeze(ServerPlayer player) {
		Anchor anchor = FROZEN.remove(player.getUUID());
		if (anchor != null) {
			player.setPermanentlyInvulnerable(anchor.wasInvulnerable);
		}
	}

	/**
	 * Clears what an earlier login may have left behind. Nobody can be held at the moment they join,
	 * and the invulnerable flag travels with the player data, so this is the one place where the
	 * leftovers of a freeze that never got released can be undone.
	 */
	public static void repairOnJoin(ServerPlayer player) {
		FROZEN.remove(player.getUUID());
		if (player.isPermanentlyInvulnerable()) {
			player.setPermanentlyInvulnerable(false);
		}
	}

	public static boolean isFrozen(ServerPlayer player) {
		return FROZEN.containsKey(player.getUUID());
	}

	public static void clear() {
		FROZEN.clear();
	}

	/**
	 * Pulls a frozen player back to the anchor. Called from the movement handler, because dropping the
	 * packet also drops the vanilla correction that would otherwise tell the client to stop moving.
	 */
	public static void correctIfNeeded(ServerPlayer player) {
		Anchor anchor = FROZEN.get(player.getUUID());
		if (anchor == null || anchor.level != player.level()) {
			return;
		}

		long now = System.currentTimeMillis();
		if (now - anchor.lastCorrectionAt < CORRECTION_INTERVAL_MILLIS) {
			return;
		}
		anchor.lastCorrectionAt = now;
		player.connection.teleport(anchor.x, anchor.y, anchor.z, anchor.yRot, anchor.xRot);
	}

	/**
	 * The position a player is held at. Guarded by the server thread that handles the packets.
	 */
	private static final class Anchor {
		private final ServerLevel level;
		private final double x;
		private final double y;
		private final double z;
		private final float yRot;
		private final float xRot;
		private final boolean wasInvulnerable;
		private long lastCorrectionAt;

		private Anchor(ServerPlayer player, boolean wasInvulnerable) {
			this.level = player.level();
			this.x = player.getX();
			this.y = player.getY();
			this.z = player.getZ();
			this.yRot = player.getYRot();
			this.xRot = player.getXRot();
			this.wasInvulnerable = wasInvulnerable;
		}
	}
}
