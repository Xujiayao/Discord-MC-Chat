package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.MinecraftTestBootstrap;
import com.xujiayao.discord_mc_chat.minecraft.events.MinecraftEvents;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FilterMask;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class CommandBroadcastTest {

	@BeforeAll
	static void init() {
		MinecraftTestBootstrap.init();
	}

	private static CommandContext<CommandSourceStack> context(String input) {
		var dispatcher = new CommandDispatcher<CommandSourceStack>();
		var source = new CommandSourceStack(CommandSource.NULL, Vec3.ZERO, Vec2.ZERO, null,
				PermissionSet.ALL_PERMISSIONS, Component.literal("console"), null);
		return new CommandContextBuilder<>(dispatcher, source, dispatcher.getRoot(), 0).build(input);
	}

	private static ChatType.Bound bound(ResourceKey<ChatType> type) {
		return new ChatType.Bound(Holder.Reference.createStandAlone(new HolderOwner<>() {}, type), Component.empty(), Optional.empty());
	}

	@Test
	void onlyExplicitUnrestrictedSelectorsQualify() {
		for (String alias : List.of("msg", "tell", "w")) {
			assertTrue(CommandBroadcast.isAllPlayersMessage(alias + " @a hello"));
			for (String target : List.of("@s", "@p", "@a[limit=1]", "@a[team=admin]", "Alice")) {
				String input = alias + " " + target + " hello";
				Consumer<PlayerChatMessage> original = message -> fail("must not run during registration");
				assertSame(original, CommandBroadcast.observe(context(input), original, ChatType.MSG_COMMAND_INCOMING));
			}
		}
		assertFalse(CommandBroadcast.isAllPlayersMessage("execute run msg @a hello"));
		assertFalse(CommandBroadcast.isAllPlayersMessage("teammsg @a hello"));
		assertTrue(CommandBroadcast.coversAll(List.of("B", "A"), List.of("A", "B")));
		assertFalse(CommandBroadcast.coversAll(List.of("A"), List.of("A", "B")));
		assertFalse(CommandBroadcast.coversAll(List.of("A", "A"), List.of("A", "B")));
		assertFalse(CommandBroadcast.coversAll(List.of(), List.of()));
	}

	@Test
	void commandEvidenceIsScopedToOneNormalCompletion() {
		var ctx = context("say hello");
		var type = bound(ChatType.SAY_COMMAND);
		var output = new ArrayList<PlayerChatMessage>();
		EventManager.register(MinecraftEvents.SourceSay.class, event -> {
			if (event.commandContext() == ctx) output.add(event.playerChatMessage());
		});
		var message = PlayerChatMessage.system("hello");
		CommandBroadcast.finish(message, null, type); // Ordinary player chat has no command scope.
		CommandBroadcast.finishMessage(ctx.getSource(), List.of(), message);
		Consumer<PlayerChatMessage> complete = m -> {
			CommandBroadcast.enter(m, ctx.getSource(), type);
			CommandBroadcast.finish(m, null, type);
		};

		// A callback returning normally, or the command overload reaching only its inner call, is not enough.
		CommandBroadcast.observe(ctx, m -> {}, ChatType.SAY_COMMAND).accept(message);
		CommandBroadcast.observe(ctx, m -> CommandBroadcast.enter(m, ctx.getSource(), type), ChatType.SAY_COMMAND).accept(message);
		CommandBroadcast.observe(ctx, m -> CommandBroadcast.finish(m, null, type), ChatType.SAY_COMMAND).accept(message);
		CommandBroadcast.observe(ctx, complete.andThen(complete), ChatType.SAY_COMMAND).accept(message);
		CommandBroadcast.observe(ctx, complete, ChatType.SAY_COMMAND).accept(message.filter(FilterMask.FULLY_FILTERED));
		assertThrows(IllegalStateException.class, () -> CommandBroadcast.observe(ctx, complete.andThen(m -> {
			throw new IllegalStateException("after broadcast");
		}), ChatType.SAY_COMMAND).accept(message));
		assertTrue(output.isEmpty());

		var wrapped = CommandBroadcast.observe(ctx, complete, ChatType.SAY_COMMAND);
		wrapped.accept(message);
		wrapped.accept(message);
		assertEquals(List.of(message, message), output);
	}

	@Test
	void nestedCommandsUseIndependentEvidence() {
		var say = context("say hello");
		var me = context("me hello");
		var sequence = new ArrayList<String>();
		EventManager.register(MinecraftEvents.SourceMe.class, event -> {
			if (event.commandContext() == me) sequence.add("me");
		});
		EventManager.register(MinecraftEvents.SourceSay.class, event -> {
			if (event.commandContext() == say) sequence.add("say");
		});
		CommandBroadcast.observe(say, message -> {
			var outer = bound(ChatType.SAY_COMMAND);
			CommandBroadcast.enter(message, say.getSource(), outer);
			CommandBroadcast.observe(me, nested -> {
				var inner = bound(ChatType.EMOTE_COMMAND);
				CommandBroadcast.enter(nested, me.getSource(), inner);
				CommandBroadcast.finish(nested, null, inner);
			}, ChatType.EMOTE_COMMAND).accept(message);
			CommandBroadcast.finish(message, null, outer);
		}, ChatType.SAY_COMMAND).accept(PlayerChatMessage.system("hello"));
		assertEquals(List.of("me", "say"), sequence);
	}
}
