package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.mojang.brigadier.context.CommandContext;
import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.events.MinecraftEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collection;
import java.util.HashSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Observe the execution of a resolved command message, not the original command input. The
 * resolver may run the callback asynchronously. Bind here, not while registering the callback.
 */
public final class CommandBroadcast {

	public static final String EXECUTOR = "desc=/^\\(Lcom\\/mojang\\/brigadier\\/context\\/CommandContext;\\)I$/";
	public static final String RESOLVE = "Lnet/minecraft/commands/arguments/MessageArgument;resolveChatMessage("
			+ "Lcom/mojang/brigadier/context/CommandContext;Ljava/lang/String;Ljava/util/function/Consumer;)V";

	private static final ScopedValue<CommandBroadcast> CURRENT = ScopedValue.newInstance();
	private static final Pattern ALL_PLAYERS_MESSAGE = Pattern.compile("(?:msg|tell|w) @a .+");

	private final CommandSourceStack source;
	private final PlayerChatMessage original;
	private final ResourceKey<ChatType> type;
	private boolean entered;
	private boolean completed;
	private boolean invalid;

	private CommandBroadcast(CommandSourceStack source, PlayerChatMessage original, ResourceKey<ChatType> type) {
		this.source = source;
		this.original = original;
		this.type = type;
	}

	public static Consumer<PlayerChatMessage> observe(CommandContext<CommandSourceStack> context,
	                                                  Consumer<PlayerChatMessage> send, ResourceKey<ChatType> type) {
		if (type == ChatType.MSG_COMMAND_INCOMING && !isAllPlayersMessage(context.getInput())) return send;
		return message -> {
			CommandBroadcast attempt = new CommandBroadcast(context.getSource(), message, type);
			ScopedValue.where(CURRENT, attempt).run(() -> send.accept(message));
			if (attempt.completed && !attempt.invalid && message.filterMask() != null && message.filterMask().isEmpty()) {
				if (type == ChatType.SAY_COMMAND) {
					EventManager.post(new MinecraftEvents.SourceSay(context, message));
				} else if (type == ChatType.EMOTE_COMMAND) {
					EventManager.post(new MinecraftEvents.SourceMe(context, message));
				} else if (type == ChatType.MSG_COMMAND_INCOMING) {
					EventManager.post(new MinecraftEvents.SourceMsg(context, message));
				}
			}
		};
	}

	static boolean isAllPlayersMessage(String input) {
		return ALL_PLAYERS_MESSAGE.matcher(input).matches();
	}

	// A selector which happens to match everyone is not the same as an unrestricted @a.
	static <T> boolean coversAll(Collection<T> targets, Collection<T> players) {
		return !targets.isEmpty() && targets.size() == players.size() && new HashSet<>(targets).containsAll(players);
	}

	public static void finishMessage(CommandSourceStack source, Collection<ServerPlayer> targets, PlayerChatMessage message) {
		if (!CURRENT.isBound()) return;
		CommandBroadcast current = CURRENT.get();
		if (current.type != ChatType.MSG_COMMAND_INCOMING) return;
		current.invalid |= current.completed || current.entered || current.original != message || current.source != source
				|| !coversAll(targets, source.getServer().getPlayerList().getPlayers());
		current.completed = true;
	}

	public static void enter(PlayerChatMessage message, CommandSourceStack source, ChatType.Bound bound) {
		if (!CURRENT.isBound()) return;
		CommandBroadcast current = CURRENT.get();
		current.invalid |= current.type == ChatType.MSG_COMMAND_INCOMING || current.entered
				|| current.original != message || current.source != source || !bound.chatType().is(current.type);
		current.entered = true;
	}

	public static void finish(PlayerChatMessage message, ServerPlayer sender, ChatType.Bound bound) {
		if (!CURRENT.isBound()) return;
		CommandBroadcast current = CURRENT.get();
		if (!current.entered) return;
		current.invalid |= current.completed || current.original != message || current.source.getPlayer() != sender || !bound.chatType().is(current.type);
		current.completed = true;
	}
}
