package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.mojang.brigadier.context.CommandContext;
import com.xujiayao.discord_mc_chat.minecraft.chat.CommandBroadcast;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.commands.SayCommand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.function.Consumer;

/**
 * Observes resolved announcements from the vanilla say command.
 *
 * @author Xujiayao
 */
@Mixin(SayCommand.class)
final class MixinSayCommand {

	@ModifyArg(method = CommandBroadcast.EXECUTOR, at = @At(value = "INVOKE", target = CommandBroadcast.RESOLVE), index = 2, allow = 1)
	private static Consumer<PlayerChatMessage> dmccObserveSay(CommandContext<CommandSourceStack> context, String key,
	                                                         Consumer<PlayerChatMessage> send) {
		return CommandBroadcast.observe(context, send, ChatType.SAY_COMMAND);
	}
}
