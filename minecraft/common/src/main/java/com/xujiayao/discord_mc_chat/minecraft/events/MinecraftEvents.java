package com.xujiayao.discord_mc_chat.minecraft.events;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.xujiayao.discord_mc_chat.client.ChatSession;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;

import java.util.UUID;

/**
 * Defines events emitted by the Minecraft integration.
 *
 * @author Xujiayao
 */
public final class MinecraftEvents {

	private MinecraftEvents() {
	}

	/** The dedicated server is ready for game operations. */
	public record ServerStarted(
			MinecraftServer minecraftServer
	) {
	}

	/** The server has begun its shutdown sequence. */
	public record ServerStopping() {
	}

	/** The game server has finished stopping. */
	public record ServerStopped() {
	}

	/** A player entering the server after login checks. */
	public record PlayerJoin(
			Connection connection,
			ServerPlayer serverPlayer,
			CommonListenerCookie commonListenerCookie
	) {
	}

	/** A player leaving the server. */
	public record PlayerQuit(
			ServerPlayer serverPlayer
	) {
	}

	/** Approved chat and the session captured when the player spoke. */
	public record PlayerChat(
			UUID id,
			ChatSession.State session,
			String approvedBody,
			ServerPlayer serverPlayer
	) {
	}

	/** Raw command input observed before command output. */
	public record PlayerCommand(
			String command,
			ServerPlayer serverPlayer
	) {
	}

	/** A player death and the associated game message. */
	public record PlayerDie(
			ServerPlayer serverPlayer
	) {
	}

	/** A completed advancement eligible for announcement. */
	public record PlayerAdvancement(
			AdvancementHolder advancementHolder,
			String string,
			ServerPlayer serverPlayer,
			AdvancementProgress advancementProgress
	) {
	}

	/** A game mode change attempted by a command. */
	public record PlayerChangeGameMode(
			GameType gameType,
			ServerPlayer serverPlayer
	) {
	}

	/** A resolved server announcement. */
	public record SourceSay(
			CommandContext<CommandSourceStack> commandContext,
			PlayerChatMessage playerChatMessage
	) {
	}

	/** A transferable all-player tellraw component. */
	public record SourceTellRaw(
			CommandContext<CommandSourceStack> commandContext,
			Component component
	) {
	}

	/** An explicitly all-player private message command. */
	public record SourceMsg(
			CommandContext<CommandSourceStack> commandContext,
			PlayerChatMessage playerChatMessage
	) {
	}

	/** A resolved action broadcast. */
	public record SourceMe(
			CommandContext<CommandSourceStack> commandContext,
			PlayerChatMessage playerChatMessage
	) {
	}

	/** The game command dispatcher being initialized. */
	public record CommandRegister(
			CommandDispatcher<CommandSourceStack> dispatcher
	) {
	}

	/** Completion of a resource reload attempt. */
	public record ReloadResources(
	) {
	}
}
