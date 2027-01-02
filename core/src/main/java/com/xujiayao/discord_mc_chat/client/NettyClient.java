package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.PublicPlayerChat;
import com.xujiayao.discord_mc_chat.network.packets.MiscPackets.LatencyPingPacket;
import com.xujiayao.discord_mc_chat.network.packets.Packet;
import com.xujiayao.discord_mc_chat.network.serialization.JavaSerializerDecoder;
import com.xujiayao.discord_mc_chat.network.serialization.JavaSerializerEncoder;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.LengthFieldBasedFrameDecoder;
import io.netty.handler.codec.LengthFieldPrepender;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.concurrent.Future;

import java.util.Deque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Manages the hub connection, login timeout and reconnect schedule.
 *
 * @author Xujiayao
 */
final class NettyClient {

	private static final int MAX_RECONNECT_DELAY = 512;
	private final String host;
	private final int port;
	private final String serverName;
	private final String sharedSecret;
	private final long generation;
	private final AtomicBoolean isRunning = new AtomicBoolean(false);
	private final AtomicInteger reconnectDelay = new AtomicInteger(2); // Initial delay seconds
	// Match each pong by its echoed timestamp, oldest pending request first.
	private final Deque<LatencySample> pendingLatencySamples = new ConcurrentLinkedDeque<>();
	private volatile long connectionLatencyMillis;
	private EventLoopGroup workerGroup;
	private volatile Channel channel;
	private CompletableFuture<Boolean> initialLoginFuture;

	NettyClient(String host, int port, String serverName, String sharedSecret, long generation) {
		this.host = host;
		this.port = port;
		this.serverName = serverName;
		this.sharedSecret = sharedSecret;
		this.generation = generation;
	}

	// A connect listener may run after the handshake starts.
	boolean onConnecting(Channel candidate) {
		if (!isRunning.get() || !PendingPacketQueue.onConnecting(candidate, generation)) return false;
		channel = candidate;
		return isRunning.get();
	}

	String getServerName() {
		return serverName;
	}

	String getSharedSecret() {
		return sharedSecret;
	}

	boolean start() {
		isRunning.set(true);
		initialLoginFuture = new CompletableFuture<>();

		workerGroup = new MultiThreadIoEventLoopGroup(0,
				ExecutorServiceUtils.newThreadFactory("DMCC-NettyClient"),
				NioIoHandler.newFactory());

		connect(true);

		try {
			return initialLoginFuture.get(10, TimeUnit.SECONDS);
		} catch (Exception e) {
			LOGGER.error(I18nManager.getDmccTranslation("client.network.connect_failed"), e);
			stop();
			return false;
		}
	}

	private void connect(boolean isInitialAttempt) {
		if (!isRunning.get()) return;

		long connectStartNanos = System.nanoTime();

		Bootstrap b = new Bootstrap();
		b.group(workerGroup);
		b.channel(NioSocketChannel.class);
		b.option(ChannelOption.SO_KEEPALIVE, true);
		b.handler(new ChannelInitializer<SocketChannel>() {
			@Override
			public void initChannel(SocketChannel ch) {
				ch.pipeline().addLast(
						new IdleStateHandler(30, 15, 0),
						new LengthFieldBasedFrameDecoder(1048576, 0, 4, 0, 4),
						new LengthFieldPrepender(4),
						new JavaSerializerDecoder(),
						new JavaSerializerEncoder(),
						new ClientHandler(NettyClient.this, initialLoginFuture)
				);
			}
		});

		if (isInitialAttempt) {
			LOGGER.info(I18nManager.getDmccTranslation("client.network.connecting", host, port));
		}

		b.connect(host, port).addListener((ChannelFuture future) -> {
			if (future.isSuccess()) {
				reconnectDelay.set(1); // Reset delay on success
				connectionLatencyMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - connectStartNanos);
			} else {
				if (isInitialAttempt) {
					initialLoginFuture.completeExceptionally(future.cause());
				} else {
					LOGGER.warn(I18nManager.getDmccTranslation("client.network.reconnect_failed", reconnectDelay.get()));
					scheduleReconnect();
				}
			}
		});
	}

	/** Returns true once queued for writing; the network write can still fail. */
	boolean trySend(Packet packet) {
		// ClientDMCC falls back to the single ordered chat writer even on a live connection.
		if (packet instanceof PublicPlayerChat) return false;
		Channel currentChannel = channel;
		if (!PendingPacketQueue.isReady(currentChannel) || !currentChannel.isWritable()) {
			return false;
		}

		currentChannel.writeAndFlush(packet).addListener((ChannelFuture future) -> {
			if (!future.isSuccess()) {
				LOGGER.warn(I18nManager.getDmccTranslation("client.network.send_failed",
						packet.getClass().getSimpleName(),
						future.cause() == null ? "" : future.cause().getMessage()));
			}
		});

		return true;
	}

	void scheduleReconnect() {
		if (!isRunning.get()) return;

		releasePendingLatencySamples();

		int delay = reconnectDelay.get();
		workerGroup.schedule(() -> connect(false), delay, TimeUnit.SECONDS);

		reconnectDelay.set(Math.min(delay * 2, MAX_RECONNECT_DELAY));
	}

	void stop() {
		isRunning.set(false);
		releasePendingLatencySamples();
		if (channel != null) {
			channel.close();
		}
		if (workerGroup != null) {
			Future<?> future = workerGroup.shutdownGracefully();

			// Wait before unloading the mod, except on a Netty worker that would wait for itself.
			try {
				if (!isInNettyEventLoop()) {
					future.awaitUninterruptibly();
				}
			} catch (Exception ignored) {
			}
		}
	}

	private boolean isInNettyEventLoop() {
		Channel currentChannel = channel;
		// Fall back to the worker name while the channel is absent or being replaced.
		if (currentChannel != null && currentChannel.eventLoop().inEventLoop()) {
			return true;
		}
		return Thread.currentThread().getName().contains("DMCC-NettyClient");
	}

	/** Complete pending samples with the last measurement on disconnect. */
	private void releasePendingLatencySamples() {
		for (LatencySample sample = pendingLatencySamples.poll(); sample != null; sample = pendingLatencySamples.poll()) {
			sample.future.complete(connectionLatencyMillis);
		}
	}

	boolean isRunning() {
		return isRunning.get();
	}

	boolean isConnected() {
		return PendingPacketQueue.isReady(channel);
	}

	long getConnectionLatencyMillis() {
		return connectionLatencyMillis;
	}

	long requestLatencySample(long timeoutMillis) {
		Channel currentChannel = channel;
		if (!PendingPacketQueue.isReady(currentChannel)) {
			return -1;
		}

		long sentAtMillis = System.currentTimeMillis();
		LatencySample sample = new LatencySample(sentAtMillis);
		pendingLatencySamples.add(sample);

		try {
			currentChannel.writeAndFlush(new LatencyPingPacket(sentAtMillis));
			return sample.future.get(timeoutMillis, TimeUnit.MILLISECONDS);
		} catch (Exception ignored) {
			return connectionLatencyMillis > 0 ? connectionLatencyMillis : -1;
		} finally {
			pendingLatencySamples.remove(sample);
		}
	}

	void updateConnectionLatency(long latencyMillis) {
		connectionLatencyMillis = latencyMillis;
	}

	void completeLatencySample(long sentAtMillis, long latencyMillis) {
		for (LatencySample sample : pendingLatencySamples) {
			if (sample.sentAtMillis == sentAtMillis) {
				sample.future.complete(latencyMillis);
				return;
			}
		}
	}

	/**
	 * One outstanding latency round trip, identified by the timestamp of the ping it sent.
	 */
	private static final class LatencySample {
		final long sentAtMillis;
		final CompletableFuture<Long> future = new CompletableFuture<>();

		LatencySample(long sentAtMillis) {
			this.sentAtMillis = sentAtMillis;
		}
	}
}
