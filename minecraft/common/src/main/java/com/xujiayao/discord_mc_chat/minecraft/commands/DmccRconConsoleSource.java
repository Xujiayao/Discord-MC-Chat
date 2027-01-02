package com.xujiayao.discord_mc_chat.minecraft.commands;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.rcon.RconConsoleSource;
import org.jspecify.annotations.NonNull;

/**
 * Collects remote command output with one line per message.
 *
 * @author Xujiayao
 */
final class DmccRconConsoleSource extends RconConsoleSource {

	private final StringBuilder buffer = new StringBuilder();

	DmccRconConsoleSource(MinecraftServer server) {
		super(server);
	}

	@NonNull
	@Override
	public synchronized String getCommandResponse() {
		return buffer.toString();
	}

	@Override
	public synchronized void sendSystemMessage(@NonNull Component message) {
		if (!buffer.isEmpty()) {
			buffer.append('\n');
		}
		buffer.append(message.getString());
	}
}
