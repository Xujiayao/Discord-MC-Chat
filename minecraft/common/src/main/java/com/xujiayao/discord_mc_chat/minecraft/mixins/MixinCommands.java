package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.mojang.brigadier.CommandDispatcher;
import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.events.MinecraftEvents;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Registers DMCC after vanilla commands on startup and resource reload.
 *
 * @author Xujiayao
 */
@Mixin(Commands.class)
final class MixinCommands {

	// Commands keeps only the parse and suggestion trees built from this dispatcher, so this is the last point it can
	// be added to; createVanilla runs it on every load and /reload
	@Inject(method = "registerVanillaCommands", at = @At("TAIL"))
	private static void registerVanillaCommands(CommandDispatcher<CommandSourceStack> dispatcher, Commands.CommandSelection commandSelection, CommandBuildContext context, CallbackInfo ci) {
		EventManager.post(new MinecraftEvents.CommandRegister(
				dispatcher
		));
	}
}
