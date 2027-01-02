package com.xujiayao.discord_mc_chat.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.xujiayao.discord_mc_chat.Constants.YAML_MAPPER;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks exact names, reload isolation and stable configuration order.
 *
 * @author Xujiayao
 */
class ServerDirectoryTest {
	@Test void onlyGameModesCanBeSelectedFromYaml() {
		assertEquals(Mode.UNSET, Mode.gameMode("standalone"));
		assertEquals(Mode.UNSET, Mode.gameMode("SINGLE_SERVER"));
		assertEquals(Mode.SINGLE_SERVER, Mode.gameMode("single_server"));
		assertEquals(Mode.MULTI_SERVER_CLIENT, Mode.gameMode("multi_server_client"));
		assertFalse(Mode.UNSET.isHub());
		assertFalse(Mode.MULTI_SERVER_CLIENT.isHub());
		assertTrue(Mode.STANDALONE.isHub());
		assertTrue(Mode.SINGLE_SERVER.isHub());
		assertEquals("standalone", Mode.STANDALONE.templateKey());
	}

	@Test void indexesAreIndependent() throws Exception {
		var first = new ServerDirectory(YAML_MAPPER.readTree("""
				multi_server:
				  servers:
				    - {name: Z, color: ' ', minecraft_version: '26.4.1'}
				    - {name: A, color: red, avatar_url: avatar}
				"""));
		var next = new ServerDirectory(YAML_MAPPER.missingNode());
		assertEquals(List.of("Z", "A"), List.copyOf(first.names()));
		assertThrows(UnsupportedOperationException.class, () -> first.names().clear());
		assertEquals("26.4.1", first.firstMinecraftVersion());
		assertEquals("white", first.find("Z").color());
		assertEquals("avatar", first.find("A").avatarUrl());
		assertNull(first.find("a"));
		assertNull(next.find("A"));
		assertEquals("", next.firstMinecraftVersion());
	}
}
