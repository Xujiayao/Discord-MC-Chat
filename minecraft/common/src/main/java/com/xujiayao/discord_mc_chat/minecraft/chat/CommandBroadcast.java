package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.mojang.brigadier.context.CommandContext;
import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.events.MinecraftEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;

import java.util.function.Consumer;

/**
 * Observe the execution of a resolved command message, not the original command input. The
 * resolver may run the callback asynchronously. Bind here, not while registering the callback.
 */
public final class CommandBroadcast {

	public static final String EXECUTOR = "desc=/^\\(Lcom\\/mojang\\/brigadier\\/context\\/CommandContext;\\)I$/";
	public static final String RESOLVE = "Lnet/minecraft/commands/arguments/MessageArgument;resolveChatMessage("
			+ "Lcom/mojang/brigadier/context/CommandContext;Ljava/lang/String;Ljava/util/function/Consumer;)V";

	private static final ScopedValue<CommandBroadcast> CURRENT = ScopedValue.newInstance();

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
		return message -> {
			CommandBroadcast attempt = new CommandBroadcast(context.getSource(), message, type);
			ScopedValue.where(CURRENT, attempt).run(() -> send.accept(message));
			if (attempt.completed && !attempt.invalid && message.filterMask() != null && message.filterMask().isEmpty()) {
				if (type == ChatType.SAY_COMMAND) {
					EventManager.post(new MinecraftEvents.SourceSay(context, message));
				} else if (type == ChatType.EMOTE_COMMAND) {
					EventManager.post(new MinecraftEvents.SourceMe(context, message));
				}
			}
		};
	}

	public static void enter(PlayerChatMessage message, CommandSourceStack source, ChatType.Bound bound) {
		CommandBroadcast current = CURRENT.orElse(null);
		if (current == null) return;
		current.invalid |= current.entered || current.original != message || current.source != source || !bound.chatType().is(current.type);
		current.entered = true;
	}

	public static void finish(PlayerChatMessage message, ServerPlayer sender, ChatType.Bound bound) {
		CommandBroadcast current = CURRENT.orElse(null);
		if (current == null || !current.entered) return;
		current.invalid |= current.completed || current.original != message || current.source.getPlayer() != sender || !bound.chatType().is(current.type);
		current.completed = true;
	}
}
