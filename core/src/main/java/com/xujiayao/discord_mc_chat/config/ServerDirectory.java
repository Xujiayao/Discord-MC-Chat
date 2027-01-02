package com.xujiayao.discord_mc_chat.config;

import tools.jackson.databind.JsonNode;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.SequencedMap;
import java.util.Set;

/**
 * Indexes the configured game servers in their original order for one configuration snapshot.
 *
 * @author Xujiayao
 */
public final class ServerDirectory {
	/** Game version and presentation settings for one server. */
	public record Server(String minecraftVersion, String avatarUrl, String color) {}

	private final SequencedMap<String, Server> servers;

	ServerDirectory(JsonNode config) {
		var index = new LinkedHashMap<String, Server>();
		for (var item : config.path("multi_server").path("servers")) {
			String color = item.path("color").asString("");
			index.putIfAbsent(item.path("name").asString(""), new Server(item.path("minecraft_version").asString(""),
					item.path("avatar_url").asString(""), color.isBlank() ? "white" : color));
		}
		servers = Collections.unmodifiableSequencedMap(index);
	}

	public Server find(String name) {
		return servers.get(name);
	}

	public Set<String> names() {
		return servers.sequencedKeySet();
	}

	public String firstMinecraftVersion() {
		return servers.isEmpty() ? "" : servers.firstEntry().getValue().minecraftVersion();
	}
}
