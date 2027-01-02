package com.xujiayao.discord_mc_chat.client;

import com.xujiayao.discord_mc_chat.Constants;
import com.xujiayao.discord_mc_chat.commands.CommandAutoCompleter;
import com.xujiayao.discord_mc_chat.commands.CommandManager;
import com.xujiayao.discord_mc_chat.commands.CommandSender;
import com.xujiayao.discord_mc_chat.commands.impl.UpdateCommand;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.Mode;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.events.CoreEvents;
import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import com.xujiayao.discord_mc_chat.network.packets.AuthPackets.AuthResponsePacket;
import com.xujiayao.discord_mc_chat.network.packets.AuthPackets.ChallengePacket;
import com.xujiayao.discord_mc_chat.network.packets.AuthPackets.DisconnectPacket;
import com.xujiayao.discord_mc_chat.network.packets.AuthPackets.HandshakePacket;
import com.xujiayao.discord_mc_chat.network.packets.AuthPackets.LoginSuccessPacket;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.DiscordRelayPacket;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.MinecraftRelayPacket;
import com.xujiayao.discord_mc_chat.network.packets.MiscPackets.KeepAlivePacket;
import com.xujiayao.discord_mc_chat.network.packets.MiscPackets.LatencyPongPacket;
import com.xujiayao.discord_mc_chat.network.packets.Packet;
import com.xujiayao.discord_mc_chat.utils.CryptUtils;
import com.xujiayao.discord_mc_chat.utils.EnvironmentUtils;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.timeout.IdleState;
import io.netty.handler.timeout.IdleStateEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Handles login, session updates and requests received from the hub.
 *
 * @author Xujiayao
 */
final class ClientHandler extends SimpleChannelInboundHandler<Packet> {

	private static final int CONSOLE_COMMAND_TIMEOUT_SECONDS = 10;
	private static final int EXECUTE_COMMAND_TIMEOUT_SECONDS = 10;

	/**
	 * Auto-complete requests read the log directory, the configuration and the Minecraft dispatcher,
	 * none of which belongs on a Netty event loop (it would stall every other packet for the duration
	 * of the lookup). A single thread keeps the answers in the order the requests arrived; daemon
	 * threads keep a pending lookup from holding up JVM shutdown.
	 */
	private static final ExecutorService AUTO_COMPLETE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
		Thread thread = ExecutorServiceUtils.newThreadFactory("DMCC-ClientAutoComplete").newThread(r);
		thread.setDaemon(true);
		return thread;
	});

	private final NettyClient client;
	private final CompletableFuture<Boolean> initialLoginFuture;
	private boolean allowReconnect = true; // Default to true for network errors

	ClientHandler(NettyClient client, CompletableFuture<Boolean> initialLoginFuture) {
		this.client = client;
		this.initialLoginFuture = initialLoginFuture;
	}

	/**
	 * A completion future failed by {@link CompletableFuture#orTimeout} surfaces the timeout either
	 * directly or wrapped, depending on which stage observes it.
	 */
	private static boolean isTimeout(Throwable ex) {
		return ex instanceof TimeoutException || ex.getCause() instanceof TimeoutException;
	}

	private static void logDiscordEventForConsole(DiscordRelayPacket p) {
		if (p.replySegments != null && !p.replySegments.isEmpty()) {
			LOGGER.info(TextSegment.toPlainText(p.replySegments));
		}
		if (p.segments != null && !p.segments.isEmpty()) {
			LOGGER.info(TextSegment.toPlainText(p.segments));
		}
		if (p.type == DiscordRelayPacket.EventType.EDIT && p.editedMessageSegments != null && !p.editedMessageSegments.isEmpty()) {
			LOGGER.info(TextSegment.toPlainText(p.editedMessageSegments));
		}
	}

	private static void logMinecraftEventForConsole(MinecraftRelayPacket p) {
		if (p.segments != null && !p.segments.isEmpty()) {
			String plain = TextSegment.toPlainText(p.segments);
			if (p.componentPlaceholder != null && !p.componentPlaceholder.isBlank() && plain.contains(p.componentPlaceholder)) {
				String replacement = p.componentText != null ? p.componentText : "";
				LOGGER.info(plain.replace(p.componentPlaceholder, replacement));
			} else {
				LOGGER.info(plain);
			}
		} else if (p.componentJson != null && !p.componentJson.isBlank()) {
			LOGGER.warn(p.componentJson);
		}
	}

	@Override
	public void channelActive(ChannelHandlerContext ctx) {
		if (!client.onConnecting(ctx.channel())) {
			ctx.close();
			return;
		}
		ctx.writeAndFlush(new HandshakePacket(client.getServerName(), Constants.VERSION, EnvironmentUtils.getMinecraftVersion()));
	}

	@Override
	public void channelInactive(ChannelHandlerContext ctx) {
		ChatSession.disconnect(ctx.channel());
		if (!PendingPacketQueue.onConnectionLost(ctx.channel())) return;
		LOGGER.warn(I18nManager.getDmccTranslation("client.network.disconnected_generic"));

		// Trigger reconnection if this was not an intentional stop AND the server didn't explicitly reject us
		if (client.isRunning()) {
			if (allowReconnect) {
				LOGGER.warn(I18nManager.getDmccTranslation("client.network.reconnecting"));
				client.scheduleReconnect();
			} else {
				// If reconnect is disallowed (e.g. kicked/banned), stop the client.
				client.stop();
			}
		}
		// ELSE: If client.isRunning() is false, it means stop() was called externally (e.g. server shutdown).
		// We do NOT need to call client.stop() again here, as that would be redundant and potentially risky.
	}

	@Override
	protected void channelRead0(ChannelHandlerContext ctx, Packet packet) {
		if (!PendingPacketQueue.isCurrent(ctx.channel())) return;
		switch (packet) {
			case ChallengePacket p -> {
				String hash = CryptUtils.sha256(p.salt + client.getSharedSecret());
				ctx.writeAndFlush(new AuthResponsePacket(hash));
			}
			case LoginSuccessPacket p -> {
				if (p.chatProtocol != ChatPackets.PROTOCOL || p.chatRoute == null || p.chatRoute.isBlank()
						|| p.profile == null || PendingPacketQueue.isReady(ctx.channel()) || !I18nManager.load(p.language)) {
					allowReconnect = false;
					initialLoginFuture.complete(false);
					ctx.close();
					return;
				}
				ChatSession.login(ctx.channel(), p.chatRoute, p.publishChat, p.notifySource, p.personalFilters, p.profile);
				if (!PendingPacketQueue.onAuthenticated(ctx.channel(), p.chatRoute)) {
					ChatSession.disconnect(ctx.channel());
					ctx.close();
					return;
				}
				Constants.REQUIRE_LINKING_ENABLED.set(p.requireLinkingEnabled);
				// The value decides which packets a frozen player may still send, so keep it comparable
				Constants.UNLINKED_PLAYER_ACTION.set(p.unlinkedPlayerAction != null ? p.unlinkedPlayerAction.trim().toLowerCase(Locale.ROOT) : "none");
				ConsoleLogTailer.updateEnabled(p.consoleForwardingEnabled);
				LOGGER.info(I18nManager.getDmccTranslation("client.network.connected"));

				if (!initialLoginFuture.isDone()) {
					initialLoginFuture.complete(true);
				}
			}
			case ChatPackets.ProfileUpdate p -> {
				if (PendingPacketQueue.isReady(ctx.channel()) && p.profile != null) ChatSession.update(ctx.channel(), p.profile);
			}
			case ChatPackets.SourceMentionNotice p -> {
				if (PendingPacketQueue.isReady(ctx.channel()) && ChatSession.current().notifySource()) EventManager.post(p);
			}
			case CommandPackets.Info.RequestPacket p -> {
				CommandPackets.Info.ResponsePacket response = NetworkManager.createResponsePacket();
				ctx.writeAndFlush(new CommandPackets.Info.ResponsePacket(p.requestId, response.serverName, -1, response));
			}
			case LatencyPongPacket p -> {
				long latency = Math.max(0, System.currentTimeMillis() - p.sentAtMillis);
				client.updateConnectionLatency(latency);
				// The timestamp echoes the ping this pong belongs to, so only that request is answered.
				client.completeLatencySample(p.sentAtMillis, latency);
			}
			case CommandPackets.Execute.RequestPacket p -> {
				// Handle DMCC command execution with OP level credential for edge authorization
				StringBuilder responseBuilder = new StringBuilder();
				byte[][] fileDataHolder = new byte[1][];
				String[] fileNameHolder = new String[1];

				CommandSender captureSender = new CommandSender() {
					@Override
					public void reply(String message) {
						if (!responseBuilder.isEmpty()) {
							responseBuilder.append("\n");
						}
						responseBuilder.append(message);
					}

					@Override
					public void replyWithFile(String message, byte[] fileData, String fileName) {
						reply(message);
						fileDataHolder[0] = fileData;
						fileNameHolder[0] = fileName;
					}

					@Override
					public int getOpLevel() {
						return p.opLevel;
					}
				};

				try {
					// Bounded like the console branch below: a command that never completes must still
					// be answered, otherwise the request stays pending on the server forever. A timeout
					// is reported the same way there - with the output captured so far.
					CommandManager.executeAndWait(captureSender, p.command, p.args)
							.orTimeout(EXECUTE_COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
							.whenComplete((_, ex) -> {
								CommandPackets.Execute.ResponsePacket response;
								if (ex != null && !isTimeout(ex)) {
									response = new CommandPackets.Execute.ResponsePacket(p.requestId, I18nManager.getDmccTranslation("commands.execution_failed", ex.getMessage()));
								} else if (fileDataHolder[0] != null) {
									String prefixedFileName = client.getServerName() + "_" + fileNameHolder[0];
									response = new CommandPackets.Execute.ResponsePacket(p.requestId, responseBuilder.toString(), fileDataHolder[0], prefixedFileName);
								} else {
									response = new CommandPackets.Execute.ResponsePacket(p.requestId, responseBuilder.toString());
								}
								ctx.writeAndFlush(response);
							});
				} catch (Exception e) {
					ctx.writeAndFlush(new CommandPackets.Execute.ResponsePacket(p.requestId, I18nManager.getDmccTranslation("commands.execution_failed", e.getMessage())));
				}
			}
			case CommandPackets.Console.RequestPacket p -> {
				// Handle Minecraft command execution via CoreEvents with callback-based completion
				StringBuilder responseBuilder = new StringBuilder();

				CommandSender captureSender = new CommandSender() {
					@Override
					public void reply(String message) {
						if (!responseBuilder.isEmpty()) {
							responseBuilder.append("\n");
						}
						responseBuilder.append(message);
					}

					@Override
					public int getOpLevel() {
						return p.opLevel;
					}
				};

				CompletableFuture<Void> completionFuture = new CompletableFuture<>();

				EventManager.post(new CoreEvents.MinecraftCommandExecutionEvent(captureSender, p.commandLine, completionFuture));

				// Use the completion future with a timeout to send the response reliably
				completionFuture
						.orTimeout(CONSOLE_COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
						.whenComplete((_, _) -> ctx.writeAndFlush(new CommandPackets.Console.ResponsePacket(p.requestId, responseBuilder.toString())));
			}
			case CommandPackets.Execute.AutoCompleteRequestPacket p -> AUTO_COMPLETE_EXECUTOR.execute(() -> {
				// Handle DMCC command auto-complete with OP level filtering
				List<String> suggestions = CommandAutoCompleter.getSuggestions(p.input, p.opLevel);
				ctx.writeAndFlush(new CommandPackets.Execute.AutoCompleteResponsePacket(p.requestId, suggestions));
			});
			case CommandPackets.Console.AutoCompleteRequestPacket p -> AUTO_COMPLETE_EXECUTOR.execute(() -> {
				// Handle Minecraft command auto-complete via CoreEvents
				List<String> suggestions = new ArrayList<>();
				EventManager.post(new CoreEvents.MinecraftCommandAutoCompleteEvent(p.input, p.opLevel, suggestions));
				ctx.writeAndFlush(new CommandPackets.Console.AutoCompleteResponsePacket(p.requestId, suggestions));
			});
			case CommandPackets.Link.ResponsePacket p -> // Handle link code response from server - notify the player
					EventManager.post(new CoreEvents.LinkCodeResponseEvent(p.minecraftUuid, p.code, p.alreadyLinked, p.discordName != null ? p.discordName : "", p.joinCheck));
			case CommandPackets.Unlink.ResponsePacket p -> // Handle unlink response from server - notify the player
					EventManager.post(new CoreEvents.UnlinkResponseEvent(p.minecraftUuid, p.success, p.discordName != null ? p.discordName : ""));
			case CommandPackets.Link.OpSyncPacket p -> // Handle OP sync from server - apply OP levels to Minecraft players
					EventManager.post(new CoreEvents.OpSyncEvent(p.opLevels));
			case CommandPackets.Link.StatePacket p -> // Handle linking state push from server - release held players
					EventManager.post(new CoreEvents.LinkStateEvent(p.minecraftUuid, p.linked));
			case DiscordRelayPacket p -> {
				// Handle Discord event forwarded from server - render in Minecraft
				if (ModeManager.getMode() == Mode.MULTI_SERVER_CLIENT) {
					logDiscordEventForConsole(p);
				}
				switch (p.type) {
					case CHAT -> EventManager.post(new CoreEvents.DiscordChatMessageEvent(
							p.segments,
							p.replySegments,
							p.mentionNotificationText,
							p.mentionNotificationStyle,
							p.mentionedPlayerUuids,
							p.mentionEveryone
					));
					case COMMAND -> EventManager.post(new CoreEvents.DiscordCommandEvent(p.segments));
					case REACTION -> EventManager.post(new CoreEvents.DiscordReactionEvent(
							p.segments,
							p.replySegments
					));
					case EDIT -> EventManager.post(new CoreEvents.DiscordEditEvent(
							p.segments,
							p.replySegments,
							p.editedMessageSegments
					));
					case DELETE -> EventManager.post(new CoreEvents.DiscordDeleteEvent(
							p.segments,
							p.replySegments
					));
					// A null type cannot be dispatched anywhere; ignoring it matches the former
					// implicit default instead of throwing on the event loop.
					case null, default -> {
					}
				}
			}
			case MinecraftRelayPacket p -> {
				if (ModeManager.getMode() == Mode.MULTI_SERVER_CLIENT) {
					logMinecraftEventForConsole(p);
				}

				EventManager.post(new CoreEvents.MinecraftRelayMessageEvent(
						p.segments,
						p.componentJson,
						p.componentPlaceholder,
						p.mentionNotificationText,
						p.mentionNotificationStyle,
						p.mentionedPlayerUuids,
						p.mentionEveryone
				));
			}
			case DisconnectPacket p -> {
				// If we receive a DisconnectPacket, it means the server explicitly rejected us.
				// In most cases (whitelist, auth fail, version mismatch), retrying immediately won't help.
				// So we disable reconnection.
				allowReconnect = false;

				String reason = I18nManager.getDmccTranslation(p.key, p.args);
				LOGGER.error(I18nManager.getDmccTranslation("client.network.disconnected_reason", reason));

				if (!initialLoginFuture.isDone()) {
					initialLoginFuture.complete(false);
				}
				ctx.close();
			}
			case CommandPackets.Update.ResponsePacket p -> UpdateCommand.completeRequest(p.requestId, p);
			case null, default ->
					LOGGER.warn(I18nManager.getDmccTranslation("client.network.unexpected_packet", packet == null ? "null" : packet.getClass().getSimpleName()));
		}
	}

	@Override
	public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
		if (evt instanceof IdleStateEvent e) {
			if (e.state() == IdleState.WRITER_IDLE) {
				ctx.writeAndFlush(new KeepAlivePacket());
			}
		} else {
			super.userEventTriggered(ctx, evt);
		}
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
		LOGGER.error(I18nManager.getDmccTranslation("client.network.connect_failed"), cause);
		if (!initialLoginFuture.isDone()) {
			initialLoginFuture.complete(false);
		}
		ctx.close();
	}
}
