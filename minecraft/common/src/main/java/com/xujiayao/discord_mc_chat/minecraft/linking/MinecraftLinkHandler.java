package com.xujiayao.discord_mc_chat.minecraft.linking;

import com.xujiayao.discord_mc_chat.Constants;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.events.CoreEvents;
import com.xujiayao.discord_mc_chat.events.EventManager;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Routes account replies to pending logins or online players.
 *
 * @author Xujiayao
 */
public final class MinecraftLinkHandler {
	private MinecraftLinkHandler() {}

	public static void register(Supplier<MinecraftServer> current) {
		EventManager.register(CoreEvents.LinkCodeResponseEvent.class, event -> {
			UUID id = parseId(event.playerUuid());
			if (id == null || LoginGate.onResponse(id, event)) return;
			withPlayer(current, id, player -> {
				if (event.alreadyLinked()) {
					if (!event.joinCheck()) player.sendSystemMessage(buildAlreadyLinkedMessage(event.discordName()));
				} else if (event.code() != null) {
					holdUnlinkedPlayer(player, event.code(), event.joinCheck());
				}
			});
		});
		EventManager.register(CoreEvents.UnlinkResponseEvent.class, event ->
				withPlayer(current, parseId(event.playerUuid()), player -> player.sendSystemMessage(Component.literal(
						event.success() ? I18nManager.getDmccTranslation("commands.unlink.success_minecraft", event.discordName())
								: I18nManager.getDmccTranslation("commands.unlink.not_linked")))));
		EventManager.register(CoreEvents.LinkStateEvent.class, event -> {
			if (!event.linked()) return;
			withPlayer(current, parseId(event.playerUuid()), player -> {
				if (!PlayerFreezeManager.isFrozen(player)) return;
				PlayerFreezeManager.unfreeze(player);
				player.sendSystemMessage(Component.literal(I18nManager.getDmccTranslation("linking.require_linking.released")));
			});
		});
	}

	private static UUID parseId(String id) {
		if (id == null) return null;
		try {
			return UUID.fromString(id);
		} catch (IllegalArgumentException ignored) {
			return null;
		}
	}

	private static void withPlayer(Supplier<MinecraftServer> current, UUID id, Consumer<ServerPlayer> action) {
		var server = current.get();
		if (id == null || server == null) return;
		server.execute(() -> {
			if (current.get() != server) return;
			var player = server.getPlayerList().getPlayer(id);
			if (player != null) action.accept(player);
		});
	}

	private static Component buildNotLinkedMessage(String code) {
		String command = "/link code: " + code;
		return Component.empty()
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.not_linked_1")))
				.append(buildClickable(command, new ClickEvent.CopyToClipboard(command), "linking.tooltip.click_to_copy"))
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.not_linked_2")))
				.append(buildClickable("/dmcc link", new ClickEvent.SuggestCommand("/dmcc link"), "linking.tooltip.click_to_run"))
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.not_linked_3")));
	}

	private static Component buildAlreadyLinkedMessage(String discordName) {
		return Component.empty()
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.already_linked_1", discordName)))
				.append(buildClickable("/dmcc unlink", new ClickEvent.SuggestCommand("/dmcc unlink"), "linking.tooltip.click_to_run"))
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.already_linked_2")));
	}

	private static Component buildClickable(String text, ClickEvent clickEvent, String tooltipKey) {
		return Component.literal("[" + text + "]").withStyle(style -> style
				.withClickEvent(clickEvent)
				.withHoverEvent(new HoverEvent.ShowText(Component.literal(I18nManager.getDmccTranslation(tooltipKey))))
				.withColor(ChatFormatting.GREEN));
	}

	private static void holdUnlinkedPlayer(ServerPlayer player, String code, boolean joinCheck) {
		if (joinCheck && Constants.REQUIRE_LINKING_ENABLED.get() && "freeze".equals(Constants.UNLINKED_PLAYER_ACTION.get())) {
			PlayerFreezeManager.freeze(player);
			player.sendSystemMessage(Component.literal(I18nManager.getDmccTranslation("linking.require_linking.frozen")));
		}
		player.sendSystemMessage(buildNotLinkedMessage(code));
	}
}
