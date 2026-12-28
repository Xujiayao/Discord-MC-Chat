package com.xujiayao.discord_mc_chat.server.message;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatLinksTest {
	@Test
	void identifiesLinksInTheUnmodifiedText() {
		String url = "https://example.invalid/a_(b_(c))/@everyone/:panel_cat:?q=a_b_c";
		String source = "😘 **[one @here](<" + url + ">)**\n(" + url + "), <HTTPS://example.invalid>。";
		List<ChatLinks.Span> links = ChatLinks.scan(source);
		assertEquals(List.of(url, url, "HTTPS://example.invalid"), links.stream().map(ChatLinks.Span::target).toList());
		assertEquals("one @here", links.getFirst().label());
		assertEquals(List.of("[one @here](<" + url + ">)", url, "<HTTPS://example.invalid>"),
				links.stream().map(span -> source.substring(span.start(), span.end())).toList());
	}

	@Test
	void aliasesAndStarsInPathsAreNotFormattingDelimiters() {
		String url = "https://example.invalid/a*b/@everyone/:panel_cat:";
		assertEquals(url, ChatLinks.scan("**" + url + "**.").getFirst().target());
	}

	@Test
	void malformedTargetsAreStillProtectedButNeverActivated() {
		for (String raw : List.of("https://", "https://test@example.invalid/@everyone", "https://bad%/a_b_c",
				"[label](https://example.invalid/abc", "<https://example.invalid/@here", "https://example.invalid:99999/")) {
			var span = ChatLinks.scan(raw).getFirst();
			assertNull(span.target(), raw);
			assertEquals(raw, raw.substring(span.start(), span.end()));
		}
	}

	@Test
	void longBracketRunsAndNestedPathsDoNotNeedRecursion() {
		String url = "https://example.invalid/" + "(".repeat(10000) + "a" + ")".repeat(10000);
		assertEquals(url, ChatLinks.scan("[".repeat(10000) + url).getFirst().target());
	}
}
