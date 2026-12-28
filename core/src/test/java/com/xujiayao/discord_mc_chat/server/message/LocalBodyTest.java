package com.xujiayao.discord_mc_chat.server.message;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile.ALL;
import static com.xujiayao.discord_mc_chat.network.message.TextSegment.toPlainText;
import static com.xujiayao.discord_mc_chat.server.message.MinecraftMessageParser.notificationTokens;
import static com.xujiayao.discord_mc_chat.server.message.MinecraftMessageParser.parseLocal;
import static com.xujiayao.discord_mc_chat.server.message.MinecraftMessageParser.parseNotificationTokens;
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
	void notificationLookupCarriesOnlyDistinctTokensEvenWithVisualMentionsDisabled() {
		String raw = "Private words @Test User, @test! @TEST user @Unknown trailing words @here @everyone";
		assertEquals(List.of("@Test User", "@test", "@Unknown", "@here", "@everyone"), notificationTokens(raw, profile(0)));
		assertEquals(List.of("@Test", "@Unknown", "@here", "@everyone"), notificationTokens(raw, LocalRenderProfile.plain(0)));
		assertEquals(List.of("@Before", "@After"), notificationTokens("@Before [@everyone](<" + URL + ">), "
				+ URL + " @After", profile(ALL)));
	}

	@Test
	void notificationLookupDoesNotExposeSentencesOrPartialWords() {
		var p = profile(ALL);
		for (String raw : List.of("user@example.invalid text@Test", "前@Test", "@Test中", "@Test@Other",
				"@@everyone", "<@123>", "\\@here", "/@Test", URL, "@" + "x".repeat(33), "@Test" + " ".repeat(4096))) {
			assertTrue(notificationTokens(raw, p).isEmpty(), raw);
		}
		StringBuilder many = new StringBuilder();
		for (int i = 0; i < 40; i++) many.append("@u").append(i).append(' ');
		assertEquals(32, notificationTokens(many.toString(), p).size());
	}

	@Test
	void lookupRequestsHaveNoDisplayOrDiscordPayloadAndNeverMatchPrefixes() {
		var group = parseNotificationTokens(List.of("@EVERYONE", "@here", "@everyone"));
		assertTrue(group.mentionEveryone());
		assertEquals("", group.discordContent());
		assertTrue(group.minecraftSegments().isEmpty());
		assertTrue(group.mentionedPlayerUuids().isEmpty());
		var invalid = parseNotificationTokens(List.of("@everyone trailing", "@everyone中", "@here!", "@here\n", "@unknown @everyone",
				"@here " + URL, "@" + "a".repeat(101), "@", "not a token"));
		assertFalse(invalid.mentionEveryone());
		assertTrue(invalid.mentionedPlayerUuids().isEmpty());
		assertFalse(parseNotificationTokens(java.util.Collections.nCopies(33, "@everyone")).mentionEveryone());
	}

	@Test
	void notificationCandidatesUseTheOriginalWordBoundaries() {
		for (String raw : List.of("@everyone中", "x__@everyone__", "@@here", "@here@other", "\\@everyone", URL)) {
			assertFalse(MinecraftMessageParser.parsePublicChat(raw, false, false, true).mentionEveryone(), raw);
		}
		assertTrue(MinecraftMessageParser.parsePublicChat("**@here**", false, false, true).mentionEveryone());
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
