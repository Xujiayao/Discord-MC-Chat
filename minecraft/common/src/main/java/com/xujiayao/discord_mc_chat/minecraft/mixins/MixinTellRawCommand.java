package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.mojang.brigadier.Command;
import com.xujiayao.discord_mc_chat.minecraft.chat.CommandBroadcast;
import com.xujiayao.discord_mc_chat.minecraft.chat.TellRawBroadcast;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.TellRawCommand;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Observes per-recipient tellraw output and the original command result.
 *
 * @author Xujiayao
 */
@Mixin(TellRawCommand.class)
final class MixinTellRawCommand {

	@ModifyArg(method = "register", at = @At(value = "INVOKE", target = "Lcom/mojang/brigadier/builder/RequiredArgumentBuilder;"
			+ "executes(Lcom/mojang/brigadier/Command;)Lcom/mojang/brigadier/builder/ArgumentBuilder;"), index = 0, allow = 1)
	private static Command<CommandSourceStack> dmccObserveTellRaw(Command<CommandSourceStack> command) {
		return TellRawBroadcast.observe(command);
	}

	@ModifyArg(method = CommandBroadcast.EXECUTOR, at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/arguments/ComponentArgument;"
			+ "getResolvedComponent(Lcom/mojang/brigadier/context/CommandContext;Ljava/lang/String;Lnet/minecraft/world/entity/Entity;)"
			+ "Lnet/minecraft/network/chat/Component;"), index = 2, allow = 1)
	private static Entity dmccObserveRecipient(Entity target) {
		TellRawBroadcast.resolvingFor(target);
		return target;
	}

	@ModifyArg(method = CommandBroadcast.EXECUTOR, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;"
			+ "sendSystemMessage(Lnet/minecraft/network/chat/Component;)V"), index = 0, allow = 1)
	private static Component dmccObserveComponent(Component resolved) {
		TellRawBroadcast.sending(resolved);
		return resolved;
	}
}
