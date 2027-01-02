package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.xujiayao.discord_mc_chat.minecraft.chat.CommandBroadcast;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Predicate;

/**
 * Tracks completion of the inner broadcast for resolved commands.
 *
 * @author Xujiayao
 */
@Mixin(PlayerList.class)
final class MixinCommandBroadcast {

	@Unique
	private static final String DMCC_INNER = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;"
			+ "Ljava/util/function/Predicate;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V";

	@Inject(method = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;"
			+ "Lnet/minecraft/commands/CommandSourceStack;Lnet/minecraft/network/chat/ChatType$Bound;)V",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;" + DMCC_INNER), allow = 1)
	private void dmccEnterCommandBroadcast(PlayerChatMessage message, CommandSourceStack source, ChatType.Bound bound, CallbackInfo ci) {
		CommandBroadcast.enter(message, source, bound);
	}

	@Inject(method = DMCC_INNER, at = @At("TAIL"), allow = 1)
	private void dmccFinishCommandBroadcast(PlayerChatMessage message, Predicate<ServerPlayer> filter,
	                                        ServerPlayer sender, ChatType.Bound bound, CallbackInfo ci) {
		CommandBroadcast.finish(message, sender, bound);
	}
}
