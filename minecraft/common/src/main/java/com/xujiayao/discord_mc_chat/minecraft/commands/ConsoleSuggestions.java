package com.xujiayao.discord_mc_chat.minecraft.commands;

import com.mojang.brigadier.suggestion.Suggestion;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.server.MinecraftServer;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Collects Brigadier completions within a single remote request's time budget.
 *
 * @author Xujiayao
 */
final class ConsoleSuggestions {
	private static final long TIMEOUT_NANOS = TimeUnit.MILLISECONDS.toNanos(500);

	private ConsoleSuggestions() {}

	static List<String> suggest(MinecraftServer server, String input, int level) {
		long deadline = System.nanoTime() + TIMEOUT_NANOS;
		var result = server.submit(() -> {
			if (expired(deadline)) return CompletableFuture.completedFuture(List.<String>of());
			var source = ConsoleCommands.source(server, new DmccRconConsoleSource(server), level);
			var context = new ConsoleSuggestionContext(source);
			return collect(input, text -> lookup(server, text, context, deadline));
		}).thenCompose(Function.identity());
		try {
			// Only the core autocomplete worker can wait. A game-thread caller gets ready results.
			if (server.isSameThread()) return result.getNow(List.of());
			return result.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return List.of();
		} catch (TimeoutException | ExecutionException | RuntimeException ignored) {
			return List.of();
		} finally {
			if (!result.isDone()) result.cancel(false);
		}
	}

	private static boolean expired(long deadline) {
		return System.nanoTime() - deadline >= 0;
	}

	private static CompletableFuture<Choices> lookup(MinecraftServer server, String input, SuggestionContext context, long deadline) {
		if (expired(deadline)) return CompletableFuture.completedFuture(Choices.EMPTY);
		// Async suggestions may complete on a mod thread. Start each new parse on the game thread.
		return server.submit(() -> {
			if (expired(deadline)) return CompletableFuture.completedFuture(Choices.EMPTY);
			var parsed = server.getCommands().suggestionBox().parse(input, context);
			boolean root = !input.contains(" ");
			Set<String> allowed = new HashSet<>();
			if (root) {
				for (var child : parsed.parseResults().getContext().getRootNode().getChildren()) {
					if (!child.getName().isEmpty() && child.canUse(context)) allowed.add(child.getName());
				}
			}
			return parsed.computeSuggestions().thenApply(suggestions -> {
				var values = new LinkedHashSet<String>();
				for (Suggestion suggestion : suggestions.getList()) {
					if (!root || allowed.contains(suggestion.getText())) values.add(suggestion.apply(input));
				}
				return new Choices(List.copyOf(values), !root || allowed.contains(input));
			});
		}).thenCompose(Function.identity());
	}

	/** Visible suggestions and whether probing the next argument is useful. */
	record Choices(List<String> values, boolean probeNext) {
		static final Choices EMPTY = new Choices(List.of(), false);
	}

	static CompletableFuture<List<String>> collect(String input, Function<String, CompletableFuture<Choices>> lookup) {
		return lookup.apply(input).thenCompose(current -> {
			if (input.isBlank() || input.endsWith(" ") || !current.probeNext()) {
				return CompletableFuture.completedFuture(current.values());
			}
			return lookup.apply(input + " ").thenCompose(next -> {
				boolean self = next.values().contains(input) || current.values().contains(input);
				var probe = self || input.length() <= 1 ? CompletableFuture.completedFuture(self)
						: lookup.apply(input.substring(0, input.length() - 1))
						.handle((previous, failure) -> failure == null && previous.values().contains(input));
				return probe.thenApply(includeSelf -> {
					var ordered = new LinkedHashSet<String>();
					if (includeSelf) ordered.add(input);
					ordered.addAll(next.values());
					ordered.addAll(current.values());
					return List.copyOf(ordered);
				});
			});
		});
	}
}
