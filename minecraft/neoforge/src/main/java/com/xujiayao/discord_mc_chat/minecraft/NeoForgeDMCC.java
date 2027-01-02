package com.xujiayao.discord_mc_chat.minecraft;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;

/**
 * Initializes DMCC on NeoForge dedicated servers.
 *
 * @author Xujiayao
 */
@Mod(value = NeoForgeDMCC.MOD_ID, dist = Dist.DEDICATED_SERVER)
public final class NeoForgeDMCC {

	public static final String MOD_ID = "discord_mc_chat";

	public NeoForgeDMCC() {
		MinecraftModBootstrap.init();
	}
}
