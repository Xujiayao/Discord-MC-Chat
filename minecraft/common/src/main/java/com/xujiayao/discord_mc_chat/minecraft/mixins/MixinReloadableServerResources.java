package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.events.MinecraftEvents;
import net.minecraft.server.ReloadableServerResources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/**
 * Signals completion of a dedicated server resource reload.
 *
 * @author Xujiayao
 */
@Mixin(ReloadableServerResources.class)
final class MixinReloadableServerResources {

	// NeoForge recompilation renumbers lambdas. Observe the named method's future on success and failure.
	@Inject(method = "loadResources", at = @At("RETURN"))
	private static void loadResources(CallbackInfoReturnable<CompletableFuture<ReloadableServerResources>> cir) {
		cir.getReturnValue().whenComplete((resources, throwable) -> EventManager.post(new MinecraftEvents.ReloadResources()));
	}
}
