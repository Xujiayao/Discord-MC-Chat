package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.mojang.brigadier.Command;
import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.events.MinecraftEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ComponentArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * A tellraw component can resolve differently for each target. Only publish the original
 * component if every vanilla resolution preserved it, including styles and interactions.
 * Never re-resolve the argument or promote one recipient's personalized result to a relay.
 */
public final class TellRawBroadcast {

	private static final ScopedValue<TellRawBroadcast> CURRENT = ScopedValue.newInstance();

	private final Component raw;
	private final Set<UUID> remaining;
	private int observed;
	private boolean resolving;
	private boolean invalid;

	TellRawBroadcast(Component raw, Collection<UUID> players) {
		this.raw = raw;
		remaining = new HashSet<>(players);
	}

	public static Command<CommandSourceStack> observe(Command<CommandSourceStack> original) {
		return context -> {
			if (!isAllPlayers(context.getInput())) return original.run(context);

			var online = context.getSource().getServer().getPlayerList().getPlayers();
			var raw = ComponentArgument.getRawComponent(context, "message");
			var attempt = new TellRawBroadcast(raw, online.stream().map(ServerPlayer::getUUID).toList());
			int count = ScopedValue.where(CURRENT, attempt).call(() -> original.run(context));
			if (attempt.complete(count)) {
				EventManager.post(new MinecraftEvents.SourceTellRaw(context, raw));
			}
			return count;
		};
	}

	static boolean isAllPlayers(String input) {
		return input.startsWith("tellraw @a ") && input.length() > "tellraw @a ".length();
	}

	public static void resolvingFor(Entity target) {
		TellRawBroadcast current = CURRENT.orElse(null);
		if (current != null) current.begin(target instanceof ServerPlayer player ? player.getUUID() : null);
	}

	public static void sending(Component resolved) {
		TellRawBroadcast current = CURRENT.orElse(null);
		if (current != null) current.accept(resolved);
	}

	void begin(UUID player) {
		invalid |= resolving || !remaining.remove(player);
		resolving = true;
	}

	void accept(Component resolved) {
		invalid |= !resolving || !raw.equals(resolved);
		resolving = false;
		observed++;
	}

	boolean complete(int count) {
		return !invalid && !resolving && count > 0 && count == observed && remaining.isEmpty();
	}
}
