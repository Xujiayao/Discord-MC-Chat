package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.chat.ChatAttempt;
import com.xujiayao.discord_mc_chat.minecraft.events.MinecraftEvents;
import com.xujiayao.discord_mc_chat.minecraft.linking.PlayerFreezeManager;
import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.FilteredText;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Consumer;

/**
 * Observes player chat and command input and restricts actions during linking.
 *
 * @author Xujiayao
 */
@Mixin(ServerGamePacketListenerImpl.class)
final class MixinServerGamePacketListenerImpl {

	@Shadow
	public ServerPlayer player;

	// A descriptor survives loader-specific lambda renumbering.
	@ModifyArg(method = "desc=/^\\(Lnet\\/minecraft\\/network\\/protocol\\/game\\/ServerboundChatPacket;Ljava\\/util\\/Optional;\\)V$/",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/util/FutureChain;append(Ljava/util/concurrent/CompletableFuture;Ljava/util/function/Consumer;)V"), index = 1, allow = 1)
	private Consumer<FilteredText> dmccWrapChat(Consumer<FilteredText> original) {
		return ChatAttempt.wrap(player, original);
	}

	// Vanilla and patched runtimes capture the first two lambda arguments in different orders.
	@ModifyArg(method = "desc=/^\\((?:Lnet\\/minecraft\\/network\\/chat\\/(?:PlayerChatMessage|Component);){2}Lnet\\/minecraft\\/server\\/network\\/FilteredText;\\)V$/",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;)V"), index = 0, allow = 1)
	private PlayerChatMessage dmccArm(PlayerChatMessage message) {
		ChatAttempt.arm(message);
		return message;
	}

	@Inject(method = "broadcastChatMessage", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;getPlayerList()Lnet/minecraft/server/players/PlayerList;"), allow = 1)
	private void dmccEnterPlayer(CallbackInfo ci) {
		ChatAttempt.enterPlayer();
	}

	@Inject(method = "broadcastChatMessage", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;detectChatRateSpam()V", shift = At.Shift.AFTER), allow = 1)
	private void dmccComplete(CallbackInfo ci) {
		ChatAttempt.complete();
	}

	@Inject(method = "sendPlayerChatMessage", at = @At("HEAD"))
	private void dmccPrepare(PlayerChatMessage message, ChatType.Bound type, CallbackInfo ci) {
		ChatAttempt.prepare(player, message);
	}

	@ModifyArg(method = "sendPlayerChatMessage", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;send(Lnet/minecraft/network/protocol/Packet;)V"), index = 0, allow = 1)
	private Packet<?> dmccSending(Packet<?> packet) {
		return ChatAttempt.sending(player, packet);
	}

	// Cancelling movement also suppresses vanilla position correction.
	@Inject(method = "handleMovePlayer", at = @At("HEAD"), cancellable = true)
	private void dmccBlockFrozenMovement(CallbackInfo ci) {
		if (PlayerFreezeManager.isFrozen(player)) {
			ci.cancel();
			PlayerFreezeManager.correctIfNeeded(player);
		}
	}

	// Keep chat, /dmcc link and teleport confirmations available during a freeze.
	@Inject(method = {
			"handlePlayerAction",
			"handleUseItem",
			"handleUseItemOn",
			"handleAttack",
			"handleInteract",
			"handleSetCarriedItem",
			"handleSetCreativeModeSlot",
			"handleContainerClick",
			"handleContainerButtonClick",
			"handlePlaceRecipe",
			"handleMoveVehicle",
			"handlePaddleBoat",
			"handlePlayerInput",
			"handlePlayerCommand",
			"handleTeleportToEntityPacket"
	}, at = @At("HEAD"), cancellable = true, require = 15)
	private void dmccBlockFrozenActions(CallbackInfo ci) {
		if (PlayerFreezeManager.isFrozen(player)) {
			ci.cancel();
		}
	}

	@Inject(method = "performUnsignedChatCommand", at = @At("HEAD"))
	private void performUnsignedChatCommand(String command, CallbackInfo ci) {
		postPlayerCommand(command);
	}

	@Inject(method = "performSignedChatCommand", at = @At("HEAD"))
	private void performSignedChatCommand(ServerboundChatCommandSignedPacket packet, LastSeenMessages lastSeenMessages, CallbackInfo ci) {
		postPlayerCommand(packet.command());
	}

	private void postPlayerCommand(String command) {
		EventManager.post(new MinecraftEvents.PlayerCommand(
				command,
				player
		));
	}
}
