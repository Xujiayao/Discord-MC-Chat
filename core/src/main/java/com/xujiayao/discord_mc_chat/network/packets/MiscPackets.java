package com.xujiayao.discord_mc_chat.network.packets;

/**
 * Defines keepalive and round-trip latency packets.
 *
 * @author Xujiayao
 */
public final class MiscPackets {
	private MiscPackets() {
	}

	/** Keeps an idle game server connection active. */
	public static final class KeepAlivePacket extends Packet {
		public KeepAlivePacket() {
		}
	}

	/** Starts a round-trip latency sample. */
	public static final class LatencyPingPacket extends Packet {
		/**
		 * Sender timestamp in milliseconds.
		 */
		public final long sentAtMillis;

		public LatencyPingPacket(long sentAtMillis) {
			this.sentAtMillis = sentAtMillis;
		}
	}

	/** Echoes the timestamp of a latency probe. */
	public static final class LatencyPongPacket extends Packet {
		/**
		 * Echoed sender timestamp in milliseconds.
		 */
		public final long sentAtMillis;

		public LatencyPongPacket(long sentAtMillis) {
			this.sentAtMillis = sentAtMillis;
		}
	}
}
