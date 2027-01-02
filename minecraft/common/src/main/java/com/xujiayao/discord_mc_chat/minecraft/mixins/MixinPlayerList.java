package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.chat.ChatAttempt;
import com.xujiayao.discord_mc_chat.minecraft.events.MinecraftEvents;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Predicate;

/**
 * Tracks player joins, departures and the standard chat recipient loop.
 *
 * @author Xujiayao
 */
@Mixin(PlayerList.class)
final class MixinPlayerList {
	private static final String DMCC_INNER = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Ljava/util/function/Predicate;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V";

	@Inject(method = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;" + DMCC_INNER), allow = 1)
	private void dmccRoute(PlayerChatMessage message, ServerPlayer player, ChatType.Bound type, CallbackInfo ci) {
		ChatAttempt.route(player, message, type, ((PlayerList) (Object) this).getPlayers());
	}

	@ModifyArg(method = DMCC_INNER, at = @At(value = "INVOKE", target = "Lnet/minecraft/network/chat/OutgoingChatMessage;create(Lnet/minecraft/network/chat/PlayerChatMessage;)Lnet/minecraft/network/chat/OutgoingChatMessage;"), index = 0, allow = 1)
	private PlayerChatMessage dmccDisplay(PlayerChatMessage message) {
		return ChatAttempt.display(message);
	}

	@ModifyArg(method = DMCC_INNER, at = @At(value = "INVOKE", target = "Ljava/util/function/Predicate;test(Ljava/lang/Object;)Z"), index = 0, allow = 1)
	private Object dmccVisit(Object receiver) {
		if (receiver instanceof ServerPlayer peer) ChatAttempt.visiting(peer);
		return receiver;
	}

	@Inject(method = DMCC_INNER, at = @At("TAIL"), allow = 1)
	private void dmccFinish(PlayerChatMessage message, Predicate<ServerPlayer> filter, ServerPlayer player, ChatType.Bound type, CallbackInfo ci) {
		ChatAttempt.finish(player, message, type);
	}

	@Inject(method = "placeNewPlayer", at = @At("RETURN"))
	private void placeNewPlayer(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
		EventManager.post(new MinecraftEvents.PlayerJoin(
				connection,
				player,
				cookie
		));
	}

	@Inject(method = "remove", at = @At("RETURN"))
	private void remove(ServerPlayer player, CallbackInfo ci) {
		EventManager.post(new MinecraftEvents.PlayerQuit(
				player
		));
	}
}
