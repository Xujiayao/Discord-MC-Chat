package com.xujiayao.discord_mc_chat.minecraft;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

/** Minecraft components use the built-in registries. This does not construct a server or a world. */
public final class MinecraftTestBootstrap {
	private MinecraftTestBootstrap() {
	}

	public static synchronized void init() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}
}
