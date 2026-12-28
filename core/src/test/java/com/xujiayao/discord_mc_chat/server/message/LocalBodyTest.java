package com.xujiayao.discord_mc_chat.server.message;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile.ALL;
import static com.xujiayao.discord_mc_chat.network.message.TextSegment.toPlainText;
import static com.xujiayao.discord_mc_chat.server.message.MinecraftMessageParser.parseLocal;
import static org.junit.jupiter.api.Assertions.*;

class LocalBodyTest {
	private static final LocalRenderProfile.Alias USER = new LocalRenderProfile.Alias("Alice", "#55AAFF");
	private static final String URL = "https://example.invalid/a_(b_(c))/a_b_c/@everyone/:panel_cat:";

	private static LocalRenderProfile profile(int mask) {
		return new LocalRenderProfile(mask, "en_GB", "UTC", "Open link",
				Map.of("test", USER, "test user", new LocalRenderProfile.Alias("Bob", "green")), Set.of("panel_cat"));
	}

	@Test
	void allLocalOptionsAreIndependent() {
		String raw = "**B** @Test <t:1:T> [go](" + URL + ") :panel_cat: 😘";
		for (int mask = 0; mask <= ALL; mask++) {
			var p = profile(mask);
			List<TextSegment> segments = parseLocal(raw, p);
			String expected = (p.markdown() ? "B" : "**B**") + (p.mentions() ? " [@Alice]" : " @Test")
					+ (p.timestamps() ? " [00:00:01]" : " <t:1:T>") + (p.hyperlinks() ? " go" : " [go](" + URL + ")")
					+ " :panel_cat: " + (p.unicodeEmojis() ? ":kissing_heart:" : "😘");
			assertEquals(expected, toPlainText(segments), "mask " + mask);
			assertEquals(p.markdown(), segments.getFirst().bold);
			assertEquals(p.customEmojis(), segments.stream().anyMatch(s -> s.text.equals(":panel_cat:") && "yellow".equals(s.color)));
			assertEquals(p.hyperlinks(), segments.stream().anyMatch(s -> URL.equals(s.clickUrl) && s.text.equals("go") && s.underlined));
		}
	}

	@Test
	void addressesAndLabelsNeverGrantNotifications() {
		for (String token : List.of(URL, "[@everyone](" + URL + ")", "[@here](<" + URL + ">)", "<" + URL + ">")) {
			var sourceOnly = MinecraftMessageParser.parsePublicChat(token, false, false, true);
			assertEquals(token, sourceOnly.discordContent());
			assertEquals(token, toPlainText(sourceOnly.minecraftSegments()));
			assertFalse(sourceOnly.mentionEveryone());
			assertTrue(sourceOnly.mentionedPlayerUuids().isEmpty());
		}
	}

	@Test
	void markdownSpansLinksWithoutParsingTheirContents() {
		String raw = "**read [@here](<" + URL + ">) now**.\n(" + URL + "), @TeSt";
		var result = parseLocal(raw, profile(ALL));
		assertEquals("read @here now.\n(" + URL + "), [@Alice]", toPlainText(result));
		var links = result.stream().filter(s -> s.clickUrl != null).toList();
		assertEquals(List.of(URL, URL), links.stream().map(s -> s.clickUrl).toList());
		assertTrue(links.getFirst().bold);
		assertFalse(links.getLast().bold);
		assertEquals("Open link", links.getFirst().hoverText);
	}

	@Test
	void missingDirectoryDoesNotEnableNetworkOrAlterUnresolvedAliases() {
		String raw = "@Test User @Test x@Test @Test2 @everyone @here :panel_cat:";
		assertEquals("[@Bob] [@Alice] x@Test @Test2 [@everyone] [@here] :panel_cat:", toPlainText(parseLocal(raw, profile(ALL))));
		var cold = parseLocal(raw, profile(ALL).withoutDirectory());
		assertEquals("@Test User @Test x@Test @Test2 [@everyone] [@here] :panel_cat:", toPlainText(cold));
		assertNull(cold.getLast().color);
		assertEquals("[2 minutes ago]", toPlainText(parseLocal("<t:1:R>", profile(ALL), 121)));
	}
}
