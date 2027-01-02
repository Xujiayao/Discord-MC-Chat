package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.xujiayao.discord_mc_chat.minecraft.chat.ChatAttempt;
import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Observes the player chat packet passed to the recipient's connection.
 *
 * @author Xujiayao
 */
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class MixinChatConnection {
	@Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/network/Connection;send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V", shift = At.Shift.AFTER), allow = 1)
	private void dmccDispatched(Packet<?> packet, ChannelFutureListener listener, CallbackInfo ci) {
		ChatAttempt.dispatched(this, packet);
	}
}
