package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.mojang.brigadier.context.CommandContext;
import com.xujiayao.discord_mc_chat.minecraft.chat.CommandBroadcast;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.commands.EmoteCommands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.function.Consumer;

/**
 * Tracks the resolved action sent by the vanilla me command.
 *
 * @author Xujiayao
 */
@Mixin(EmoteCommands.class)
final class MixinEmoteCommands {

	@ModifyArg(method = CommandBroadcast.EXECUTOR, at = @At(value = "INVOKE", target = CommandBroadcast.RESOLVE), index = 2, allow = 1)
	private static Consumer<PlayerChatMessage> dmccObserveEmote(CommandContext<CommandSourceStack> context, String key,
	                                                           Consumer<PlayerChatMessage> send) {
		return CommandBroadcast.observe(context, send, ChatType.EMOTE_COMMAND);
	}
}
