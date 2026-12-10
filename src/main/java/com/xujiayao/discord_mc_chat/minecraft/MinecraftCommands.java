package com.xujiayao.discord_mc_chat.minecraft;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.serialization.MapCodec;
import com.xujiayao.discord_mc_chat.utils.MarkdownParser;
import com.xujiayao.discord_mc_chat.utils.Translations;
import com.xujiayao.discord_mc_chat.utils.Utils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.permissions.PermissionSet;

import static com.xujiayao.discord_mc_chat.Main.CONFIG;
import static net.minecraft.commands.CommandPermissionLevels.LEVEL_OWNERS;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.hasPermission;
import static net.minecraft.commands.Commands.literal;

/**
 * @author Xujiayao
 */
public class MinecraftCommands {

	public static void registerPermissionCheck() {
		Registry.register(BuiltInRegistries.PERMISSION_CHECK_TYPE, Identifier.fromNamespaceAndPath("discord-mc-chat", "whitelist"), WhitelistPermissionCheck.CODEC);
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(literal("dmcc").executes(context -> {
			context.getSource().sendSuccess(() -> Component.literal(MarkdownParser.parseMarkdown(Utils.getHelpCommandMessage(false) + Translations.translate("minecraft.mcCommands.register.helpMessageExplanation"))), false);
			return 1;
		}).then(literal("help").executes(context -> {
			context.getSource().sendSuccess(() -> Component.literal(MarkdownParser.parseMarkdown(Utils.getHelpCommandMessage(false) + Translations.translate("minecraft.mcCommands.register.helpMessageExplanation"))), false);
			return 1;
		})).then(literal("info").executes(context -> {
			context.getSource().sendSuccess(() -> Component.literal(Utils.getInfoCommandMessage()), false);
			return 1;
		})).then(literal("stats").then(argument("type", StringArgument.word()).then(argument("name", StringArgument.word()).executes(context -> {
			String type = StringArgument.getString(context, "type");
			String name = StringArgument.getString(context, "name");
			context.getSource().sendSuccess(() -> Component.literal(Utils.getStatsCommandMessage(type, name, false)), false);
			return 1;
		})))).then(literal("update").executes(context -> {
			context.getSource().sendSuccess(() -> Component.literal(MarkdownParser.parseMarkdown(Utils.checkUpdate(true))), false);
			return 1;
		})).then(literal("whitelist").requires(hasPermission(WhitelistPermissionCheck.INSTANCE)).then(argument("player", StringArgument.word()).executes(context -> {
			String player = StringArgument.getString(context, "player");
			context.getSource().sendSuccess(() -> Component.literal(MarkdownParser.parseMarkdown(Utils.whitelist(player))), false);
			return 1;
		}))).then(literal("reload").requires(hasPermission(LEVEL_OWNERS)).executes(context -> {
			context.getSource().sendSuccess(() -> Component.literal(MarkdownParser.parseMarkdown(Utils.reload())), false);
			return 1;
		})));
	}

	private enum WhitelistPermissionCheck implements PermissionCheck {
		INSTANCE;

		private static final MapCodec<WhitelistPermissionCheck> CODEC = MapCodec.unit(INSTANCE);

		@Override
		public boolean check(PermissionSet permissions) {
			PermissionLevel level = CONFIG.generic.whitelistRequiresAdmin ? PermissionLevel.OWNERS : PermissionLevel.ALL;
			return permissions.hasPermission(new Permission.HasCommandLevel(level));
		}

		@Override
		public MapCodec<WhitelistPermissionCheck> codec() {
			return CODEC;
		}
	}
}
