package com.xujiayao.discord_mc_chat.server.discord;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.emoji.RichCustomEmoji;

import java.util.ArrayList;
import java.util.List;

/** Cache-only hub adapter. Unknown, ambiguous and inaccessible destinations get no directory. */
public final class CachedChatDirectory {
	private CachedChatDirectory() {
	}

	public static LocalRenderProfile snapshot(LocalRenderProfile settings) {
		if (!settings.mentions() && !settings.customEmojis()) return settings.withoutDirectory();
		TextChannel channel = chatChannel();
		if (channel == null || !channel.canTalk()) return settings.withoutDirectory();

		Guild guild = channel.getGuild();
		DisplayDirectory directory = new DisplayDirectory();
		if (settings.mentions()) {
			// Do not export a guild member list. Only consider already linked, cached members who
			// can see the chat channel. In particular, never resolve missing names through REST.
			for (String id : LinkedAccountManager.getAllLinks().keySet()) {
				Member member = guild.getMemberById(id);
				if (member == null || !member.hasAccess(channel)) continue;

				List<LinkedAccountManager.LinkEntry> links;
				synchronized (LinkedAccountManager.class) {
					// The live map's values are mutable lists. Copy under the link/unlink lock.
					links = LinkedAccountManager.getLinkEntriesByDiscordId(id);
				}
				if (links.isEmpty()) continue;
				List<String> names = new ArrayList<>();
				names.add(member.getEffectiveName());
				names.add(member.getUser().getName());
				for (var link : links) names.add(link.playerName());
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

	private static TextChannel chatChannel() {
		JDA jda = DiscordManager.getJda();
		if (jda == null || jda.getStatus() != JDA.Status.CONNECTED) return null;
		String target = ConfigManager.getString("broadcasts.minecraft_to_discord.player.chat", "").trim();
		if (target.isEmpty()) return null;
		// Match the sender's name-before-ID lookup, but do not guess a guild when the name repeats.
		List<TextChannel> named = jda.getTextChannelsByName(target, true);
		if (!named.isEmpty()) return named.size() == 1 ? named.getFirst() : null;
		return target.chars().allMatch(Character::isDigit) ? jda.getTextChannelById(target) : null;
	}
}
