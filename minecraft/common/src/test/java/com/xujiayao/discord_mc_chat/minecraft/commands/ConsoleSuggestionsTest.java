package com.xujiayao.discord_mc_chat.minecraft.commands;

import com.xujiayao.discord_mc_chat.minecraft.commands.ConsoleSuggestions.Choices;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises async console completion without launching a game server.
 *
 * @author Xujiayao
 */
class ConsoleSuggestionsTest {
	@Test void incompleteLookupDoesNotBlockAndKeepsPriority() {
		var delayed = new CompletableFuture<Choices>();
		var requests = new ArrayList<String>();
		var answers = ConsoleSuggestions.collect("give", input -> {
			requests.add(input);
			return switch (input) {
				case "give" -> delayed;
				case "give " -> ready("give Alice", "give Bob");
				case "giv" -> ready("give");
				default -> throw new AssertionError(input);
			};
		});
		assertFalse(answers.isDone());
		assertEquals(List.of("give"), requests);
		delayed.complete(new Choices(List.of("give Bob", "given"), true));
		assertEquals(List.of("give", "give Alice", "give Bob", "given"), answers.join());
		assertEquals(List.of("give", "give ", "giv"), requests);
	}

	@Test void noExtraProbesOnRestrictedRootsOrTrailingSpace() {
		for (var input : List.of("notAllowed", "", "give ")) {
			var choices = ConsoleSuggestions.collect(input, q -> {
				assertEquals(input, q);
				return CompletableFuture.completedFuture(new Choices(List.of("visible"), !q.equals("notAllowed")));
			});
			assertEquals(List.of("visible"), choices.join());
		}
	}

	@Test void failedBackspaceProbeKeepsExistingSuggestions() {
		var choices = ConsoleSuggestions.collect("foo", q -> switch (q) {
			case "foo" -> ready("foobar");
			case "foo " -> ready("foo first");
			default -> CompletableFuture.failedFuture(new IllegalStateException());
		});
		assertEquals(List.of("foo first", "foobar"), choices.join());
	}

	private static CompletableFuture<Choices> ready(String... values) {
		return CompletableFuture.completedFuture(new Choices(List.of(values), true));
	}
}
