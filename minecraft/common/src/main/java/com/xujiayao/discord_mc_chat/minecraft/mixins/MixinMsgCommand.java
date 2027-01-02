package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.mojang.brigadier.context.CommandContext;
import com.xujiayao.discord_mc_chat.minecraft.chat.CommandBroadcast;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.commands.MsgCommand;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;
import java.util.function.Consumer;

/**
 * Observes explicitly all-player messages after vanilla target resolution.
 *
 * @author Xujiayao
 */
@Mixin(MsgCommand.class)
final class MixinMsgCommand {

	@ModifyArg(method = CommandBroadcast.EXECUTOR, at = @At(value = "INVOKE", target = CommandBroadcast.RESOLVE), index = 2, allow = 1)
	private static Consumer<PlayerChatMessage> dmccObserveMessage(CommandContext<CommandSourceStack> context, String key,
	                                                             Consumer<PlayerChatMessage> send) {
		return CommandBroadcast.observe(context, send, ChatType.MSG_COMMAND_INCOMING);
	}

	// A cancelled sendMessage still returns to the resolver, so require the original loop's end.
	@Inject(method = "sendMessage", at = @At("TAIL"), allow = 1)
	private static void dmccFinishMessage(CommandSourceStack source, Collection<ServerPlayer> targets,
	                                      PlayerChatMessage message, CallbackInfo ci) {
		CommandBroadcast.finishMessage(source, targets, message);
	}
}
