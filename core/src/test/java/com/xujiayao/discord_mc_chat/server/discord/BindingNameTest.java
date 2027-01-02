package com.xujiayao.discord_mc_chat.server.discord;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.User;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises binding-name callbacks with offline JDA doubles.
 *
 * @author Xujiayao
 */
class BindingNameTest {
	@Test
	void pendingFailedAndStaleLookupsFallbackToId() throws Exception {
		var field = DiscordManager.class.getDeclaredField("jda");
		field.setAccessible(true);
		var previous = field.get(null);
		assertNull(previous);
		assertEquals("1", DiscordManager.resolveDiscordUserNameAsync("1").join());
		try {
			var slow = new CompletableFuture<User>();
			field.set(null, api(slow));
			var response = DiscordManager.resolveDiscordUserNameAsync("2");
			assertFalse(response.isDone());
			slow.completeExceptionally(new IllegalStateException("offline"));
			assertEquals("2", response.get(1, TimeUnit.SECONDS));

			var stale = new CompletableFuture<User>();
			field.set(null, api(stale));
			response = DiscordManager.resolveDiscordUserNameAsync("3");
			field.set(null, api(CompletableFuture.completedFuture(user())));
			stale.complete(user());
			assertEquals("3", response.join());
			assertEquals("New", DiscordManager.resolveDiscordUserNameAsync("4").join());
		} finally {
			field.set(null, previous);
		}
	}

	private static JDA api(CompletableFuture<User> response) {
		return (JDA) Proxy.newProxyInstance(JDA.class.getClassLoader(), new Class<?>[]{JDA.class}, (_, method, _) -> {
			if (!method.getName().equals("retrieveUserById")) throw new AssertionError(method);
			return Proxy.newProxyInstance(JDA.class.getClassLoader(), new Class<?>[]{method.getReturnType()}, (_, action, _) -> {
				if (!action.getName().equals("submit")) throw new AssertionError(action);
				return response;
			});
		});
	}

	private static User user() {
		return (User) Proxy.newProxyInstance(User.class.getClassLoader(), new Class<?>[]{User.class}, (_, method, _) -> {
			if (method.getName().equals("getName")) return "New";
			throw new AssertionError(method);
		});
	}
}
