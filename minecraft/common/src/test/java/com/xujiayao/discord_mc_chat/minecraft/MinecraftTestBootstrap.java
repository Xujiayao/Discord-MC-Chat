package com.xujiayao.discord_mc_chat.minecraft;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

/** Minecraft components use the built-in registries. This does not construct a server or a world. */
public final class MinecraftTestBootstrap {
	private MinecraftTestBootstrap() {
	}

	public static synchronized void init() {
		// The unshaded test runtime contains both providers. Set this in the game test class loader,
		// not on the Gradle worker itself (which cannot see Minecraft's logging dependencies).
		System.setProperty("slf4j.provider", "org.apache.logging.slf4j.SLF4JServiceProvider");
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}
}
