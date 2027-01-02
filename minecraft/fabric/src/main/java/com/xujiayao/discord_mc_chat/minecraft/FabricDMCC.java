package com.xujiayao.discord_mc_chat.minecraft;

import net.fabricmc.api.DedicatedServerModInitializer;

/**
 * Initializes DMCC on Fabric dedicated servers.
 *
 * @author Xujiayao
 */
public final class FabricDMCC implements DedicatedServerModInitializer {

	@Override
	public void onInitializeServer() {
		MinecraftModBootstrap.init();
	}
}
