package com.xujiayao.discord_mc_chat.server.discord;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.emoji.RichCustomEmoji;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Resolves cached Discord identities and limits REST retries within a JDA session.
 *
 * @author Xujiayao
 */
final class DiscordEntities {
	private static final int CAPACITY = 4096;
	private static final Duration TTL = Duration.ofSeconds(60);
	// Only display names survive a reload. JDA objects belong to one session.
	private static final BoundedCache<String, String> NAMES = new BoundedCache<>(CAPACITY, null);
	private final BoundedCache<String, User> users = new BoundedCache<>(CAPACITY, TTL);
	private final BoundedCache<String, Boolean> missingUsers = new BoundedCache<>(CAPACITY, TTL);
	private final BoundedCache<String, Boolean> missingMembers = new BoundedCache<>(CAPACITY, TTL);

	static CompletableFuture<String> userName(JDA api, String id) {
		String cached = NAMES.get(id);
		if (cached != null) return CompletableFuture.completedFuture(cached);
		if (api == null) return CompletableFuture.completedFuture(id);
		try {
			return api.retrieveUserById(id).submit().thenApply(user -> {
				if (DiscordManager.getJda() != api) return id;
				String name = user.getName();
				NAMES.put(id, name);
				return name;
			}).completeOnTimeout(id, 5, TimeUnit.SECONDS).exceptionally(_ -> id);
		} catch (RuntimeException unavailable) {
			return CompletableFuture.completedFuture(id);
		}
	}

	User user(JDA api, String id) {
		if (api == null) return null;
		User user = users.get(id);
		if (user != null) return user;
		try {
			// A recent miss suppresses REST only. Gateway events may have filled JDA's cache.
			user = api.getUserById(id);
			if (user == null && missingUsers.get(id) == null) user = api.retrieveUserById(id).complete();
		} catch (RuntimeException unavailable) {
			user = null;
		}
		if (DiscordManager.getJda() != api) return null;
		if (user == null) missingUsers.putIfAbsent(id, true);
		else users.put(id, user);
		return user;
	}

	Member member(JDA api, String id) {
		if (api == null) return null;
		try {
			Member cached = cachedMember(api, id);
			if (cached != null) return cached;
		} catch (IllegalArgumentException invalidId) {
			return null;
		}
		if (missingMembers.get(id) != null) return null;
		for (Guild guild : api.getGuilds()) {
			if (DiscordManager.getJda() != api) return null;
			try {
				Member found = guild.retrieveMemberById(id).complete();
				if (found != null) return DiscordManager.getJda() == api ? found : null;
			} catch (RuntimeException unavailable) {
				// Other guilds can still resolve this user.
			}
		}
		missingMembers.putIfAbsent(id, true);
		return null;
	}

	/** Chat rendering only consults the guild caches. */
	static Member cachedMember(JDA api, String id) {
		if (api == null) return null;
		for (Guild guild : api.getGuilds()) {
			Member member = guild.getMemberById(id);
			if (member != null) return member;
		}
		return null;
	}

	static List<Member> members(JDA api) {
		return collect(api, Guild::getMembers, Member::getId);
	}

	static List<Role> roles(JDA api) {
		return collect(api, Guild::getRoles, Role::getId);
	}

	static List<RichCustomEmoji> emojis(JDA api) {
		return collect(api, Guild::getEmojis, RichCustomEmoji::getId);
	}

	static List<String> roleMembers(JDA api, String roleId) {
		if (api == null || roleId == null || roleId.isBlank()) return List.of();
		var ids = new LinkedHashSet<String>();
		for (Guild guild : api.getGuilds()) {
			Role role = guild.getRoleById(roleId);
			if (role == null) continue;
			for (Member member : guild.getMembersWithRoles(role)) ids.add(member.getId());
		}
		return new ArrayList<>(ids);
	}

	private static <T> List<T> collect(JDA api, Function<Guild, List<T>> extract, Function<T, String> id) {
		if (api == null) return List.of();
		var items = new LinkedHashMap<String, T>();
		for (Guild guild : api.getGuilds()) {
			for (T item : extract.apply(guild)) items.putIfAbsent(id.apply(item), item);
		}
		return new ArrayList<>(items.values());
	}
}
