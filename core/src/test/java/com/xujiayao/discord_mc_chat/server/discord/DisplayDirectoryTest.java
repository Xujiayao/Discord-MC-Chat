package com.xujiayao.discord_mc_chat.server.discord;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile.Alias;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DisplayDirectoryTest {
	private static final LocalRenderProfile ALL = LocalRenderProfile.plain(LocalRenderProfile.ALL);

	@Test
	void onlyDisplayDataIsIncludedAndAmbiguityIsSticky() {
		DisplayDirectory data = new DisplayDirectory();
		data.target(new Color(0x0099aa), Arrays.asList("Alice", "alice", "MyGameName", "shared", null));
		data.target(Color.BLUE, List.of(" SHARED ", "everyone", "HERE", "bad\nname"));
		data.target(Color.BLACK, List.of("Shared"));
		data.emoji("Panel_Cat");
		var profile = data.build(ALL);
		assertEquals(Map.of("alice", new Alias("Alice", "#0099AA"),
				"mygamename", new Alias("MyGameName", "#0099AA")), profile.aliases());
		assertEquals(Set.of("panel_cat"), profile.emojis());
		data.target(null, List.of("Alice"));
		assertTrue(profile.aliases().containsKey("alice"));
		assertFalse(data.build(ALL).aliases().containsKey("alice"));
	}

	@Test
	void disabledFeaturesDoNotPublishTheirData() {
		DisplayDirectory data = new DisplayDirectory();
		data.target(null, List.of("Player"));
		data.emoji("icon");
		assertEquals(LocalRenderProfile.plain(0), data.build(LocalRenderProfile.plain(0)));
		assertTrue(data.build(LocalRenderProfile.plain(LocalRenderProfile.MENTIONS)).emojis().isEmpty());
		assertTrue(data.build(LocalRenderProfile.plain(LocalRenderProfile.CUSTOM_EMOJIS)).aliases().isEmpty());
	}

	@Test
	void boundedIndependentOfIterationOrderAndModifiedUtfLength() throws IOException {
		for (String stem : List.of("a", "界".repeat(12), "😀".repeat(44))) {
			DisplayDirectory forward = new DisplayDirectory();
			DisplayDirectory reverse = new DisplayDirectory();
			for (int i = 0; i < 2048; i++) {
				add(forward, stem, i);
				add(reverse, stem, 2047 - i);
			}
			var profile = forward.build(ALL);
			assertEquals(profile, reverse.build(ALL));
			assertFalse(profile.aliases().isEmpty());
			assertFalse(profile.emojis().isEmpty());
			assertTrue(profile.aliases().size() <= 512 && profile.emojis().size() <= 512);
			var bytes = new ByteArrayOutputStream();
			try (var stream = new ObjectOutputStream(bytes)) {
				stream.writeObject(profile);
			}
			assertTrue(bytes.size() < 60 * 1024, "profile bytes: " + bytes.size());
		}
	}

	private static void add(DisplayDirectory data, String stem, int i) {
		data.target(new Color(i), List.of(stem + i));
		data.emoji("icon_" + i);
	}
}
