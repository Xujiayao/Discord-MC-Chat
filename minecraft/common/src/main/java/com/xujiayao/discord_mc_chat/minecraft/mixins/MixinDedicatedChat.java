package com.xujiayao.discord_mc_chat.minecraft.mixins;

import com.xujiayao.discord_mc_chat.minecraft.chat.ChatAttempt;
import net.minecraft.network.chat.ChatDecorator;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Observes the inherited chat decorator's result without changing its return value.
 *
 * @author Xujiayao
 */
@Mixin(DedicatedServer.class)
abstract class MixinDedicatedChat extends MinecraftServer {
	private MixinDedicatedChat() {
		super(null, null, null, null, null, null, null, null, null, false, null, 0L);
	}

	@Override
	public ChatDecorator getChatDecorator() {
		return ChatAttempt.observe(super.getChatDecorator());
	}
}
