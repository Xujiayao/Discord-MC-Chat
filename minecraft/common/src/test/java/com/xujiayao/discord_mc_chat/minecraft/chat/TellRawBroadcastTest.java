package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.xujiayao.discord_mc_chat.minecraft.MinecraftTestBootstrap;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TellRawBroadcastTest {

	private static final UUID A = new UUID(0, 1);
	private static final UUID B = new UUID(0, 2);

	@BeforeAll
	static void init() {
		MinecraftTestBootstrap.init();
	}

	@Test
	void tellRawOnlyAcceptsAnUnrestrictedAllSelector() {
		TellRawBroadcast.resolvingFor(null); // Private selectors install no scope.
		TellRawBroadcast.sending(Component.literal("private"));
		assertTrue(TellRawBroadcast.isAllPlayers("tellraw @a {text:'hello'}"));
		assertFalse(TellRawBroadcast.isAllPlayers("tellraw @a[team=staff] {text:'hello'}"));
		assertFalse(TellRawBroadcast.isAllPlayers("tellraw @s 'secret'"));
		assertFalse(TellRawBroadcast.isAllPlayers("execute as @a run tellraw @s 'secret'"));
	}

	@Test
	void matchingCopiesPreserveHoverStyleAndTranslation() {
		Component raw = Component.translatable("chat.type.text", Component.literal("A"), Component.literal("Hello"))
				.withStyle(s -> s.withHoverEvent(new HoverEvent.ShowText(Component.literal("hint"))));
		var command = new TellRawBroadcast(raw, List.of(A, B));
		command.begin(B);
		command.accept(raw.copy());
		assertFalse(command.complete(1));
		command.begin(A);
		command.accept(raw.copy());
		assertFalse(command.complete(1));
		assertTrue(command.complete(2));
	}

	@Test
	void onePersonalizedComponentOrMissingRecipientSuppressesTheRelay() {
		Component raw = Component.literal("hello");
		for (Component altered : List.of(Component.literal("personal"), raw.copy().withStyle(ChatFormatting.RED),
				raw.copy().withStyle(s -> s.withHoverEvent(new HoverEvent.ShowText(Component.literal("personal")))))) {
			var command = new TellRawBroadcast(raw, List.of(A, B));
			command.begin(A);
			command.accept(raw);
			command.begin(B);
			command.accept(altered);
			assertFalse(command.complete(2));
		}
		var duplicate = new TellRawBroadcast(raw, List.of(A, B));
		for (int i = 0; i < 2; i++) {
			duplicate.begin(A);
			duplicate.accept(raw);
		}
		assertFalse(duplicate.complete(2));
		assertFalse(new TellRawBroadcast(raw, List.of()).complete(0));
	}
}
