package com.xujiayao.discord_mc_chat.minecraft.linking;

import com.mojang.authlib.GameProfile;
import com.xujiayao.discord_mc_chat.Constants;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.events.CoreEvents;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Link.RequestPacket;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraft.server.players.NameAndId;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Defers vanilla login while the hub checks the {@code kick} policy.
 * Vanilla retries each tick and resumes its own checks when the hub is unavailable or times out.
 *
 * @author Xujiayao
 */
public final class LoginGate {

	private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(5);

	private static final Map<UUID, Pending> PENDING = new ConcurrentHashMap<>();

	private LoginGate() {
	}

	/** Returns true while waiting for the hub or closing a denied connection. */
	public static boolean shouldHold(MinecraftServer server, Connection connection, ServerLoginPacketListenerImpl listener, GameProfile profile) {
		if (!Constants.REQUIRE_LINKING_ENABLED.get() || !"kick".equals(Constants.UNLINKED_PLAYER_ACTION.get())) {
			return false;
		}

		if (!connection.isConnected()) {
			return true;
		}

		// Vanilla refusals take precedence over account linking.
		if (server.getPlayerList().canPlayerLogin(connection.getRemoteAddress(), new NameAndId(profile)) != null) {
			return false;
		}

		PENDING.values().removeIf(pending -> !pending.connection.isConnected());

		Pending pending = PENDING.get(profile.id());
		if (pending == null) {
			if (NetworkManager.getClient() == null) {
				return false;
			}

			PENDING.put(profile.id(), new Pending(connection));
			NetworkManager.sendPacketToServer(new RequestPacket(profile.id().toString(), profile.name(), true));
			return true;
		}

		if (pending.denied) {
			return true;
		}

		Boolean linked = pending.linked;
		if (linked == null) {
			if (System.nanoTime() - pending.startedAt > TIMEOUT_NANOS) {
				PENDING.remove(profile.id());
				return false;
			}
			return true;
		}

		if (linked) {
			PENDING.remove(profile.id());
			return false;
		}

		// Keep the denial until disconnect so later ticks cannot restart the check.
		pending.denied = true;
		listener.disconnect(Component.literal(
				I18nManager.getDmccTranslation("linking.require_linking.kick", pending.code == null ? "" : pending.code)));
		return true;
	}

	/** A pending login consumes its reply before an online player lookup. */
	static boolean onResponse(UUID id, CoreEvents.LinkCodeResponseEvent event) {
		// A manual lookup can finish after the same account starts a new login.
		if (!event.joinCheck()) return false;
		Pending pending = PENDING.get(id);
		if (pending == null) {
			return false;
		}

		pending.code = event.code();
		pending.linked = event.alreadyLinked();
		return true;
	}

	/**
	 * A login that is waiting for its answer. Written by the network thread, read by the server
	 * thread, hence the volatile fields.
	 */
	private static final class Pending {
		private final Connection connection;
		private final long startedAt = System.nanoTime();
		private volatile Boolean linked;
		private volatile String code;
		private volatile boolean denied;

		private Pending(Connection connection) {
			this.connection = connection;
		}
	}
}
