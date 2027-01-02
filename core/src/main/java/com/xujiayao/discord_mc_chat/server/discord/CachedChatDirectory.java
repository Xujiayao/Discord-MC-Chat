package com.xujiayao.discord_mc_chat.server.discord;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.emoji.RichCustomEmoji;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the local display dictionary from cached entries visible in the bound channel.
 *
 * @author Xujiayao
 */
public final class CachedChatDirectory {
	private CachedChatDirectory() {
	}

	public static LocalRenderProfile snapshot(LocalRenderProfile settings) {
		if (!settings.mentions() && !settings.customEmojis()) return settings.withoutDirectory();
		TextChannel channel = DiscordManager.playerChatChannel();
		if (channel == null) return settings.withoutDirectory();

		Guild guild = channel.getGuild();
		DisplayDirectory directory = new DisplayDirectory();
		if (settings.mentions()) {
			for (var account : LinkedAccountManager.getAllLinks().entrySet()) {
				Member member = guild.getMemberById(account.getKey());
				if (member == null || !member.hasAccess(channel)) continue;

				List<String> names = new ArrayList<>();
				names.add(member.getEffectiveName());
				names.add(member.getUser().getName());
				for (var link : account.getValue()) names.add(link.playerName());
				directory.target(member.getColors().getPrimary(), names);
			}
			for (Role role : guild.getRoles()) {
				if (role.isMentionable() && !role.isPublicRole() && !role.isManaged() && role.hasAccess(channel)) {
					directory.target(role.getColors().getPrimary(), List.of(role.getName()));
				}
			}
		}
		if (settings.customEmojis()) {
			for (RichCustomEmoji emoji : guild.getEmojis()) {
				if (emoji.isAvailable() && !emoji.isManaged() && emoji.getRoles().isEmpty()) {
					directory.emoji(emoji.getName());
				}
			}
		}
		return directory.build(settings);
	}
}
