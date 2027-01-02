package com.xujiayao.discord_mc_chat.server.discord;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.Webhook;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.requests.RestAction;
import net.dv8tion.jda.api.utils.FileUpload;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Sends messages through a single bot session and keeps blocking webhook lookups off Netty.
 *
 * @author Xujiayao
 */
final class DiscordDelivery implements AutoCloseable {
	private static final int CAPACITY = 256;
	private final JDA owner;
	private final ThreadPoolExecutor events;
	private final AtomicLong lastWarning = new AtomicLong();
	private final BoundedCache<String, Webhook> webhooks = new BoundedCache<>(128, Duration.ofMinutes(5));
	private volatile boolean closed;
	private volatile boolean consoleFailed;

	DiscordDelivery(JDA owner) {
		this.owner = owner;
		events = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(CAPACITY),
				ExecutorServiceUtils.newThreadFactory("DMCC-DiscordDelivery"));
	}

	/** Public chat already runs on its own ordered worker. Only enqueue game events and game logs here. */
	boolean enqueue(Runnable task) {
		if (!current()) return false;
		try {
			events.execute(() -> {
				if (!current()) return;
				try {
					task.run();
				} catch (RuntimeException e) {
					LOGGER.error(I18nManager.getDmccTranslation("discord.manager.broadcast_failed", e.getLocalizedMessage()), e);
				}
			});
			return true;
		} catch (RejectedExecutionException busy) {
			long now = System.nanoTime();
			long last = lastWarning.get();
			if (!events.isShutdown() && (last == 0 || now - last >= TimeUnit.MINUTES.toNanos(1))
					&& lastWarning.compareAndSet(last, now)) {
				LOGGER.warn(I18nManager.getDmccTranslation("discord.manager.delivery_busy", CAPACITY));
			}
			return false;
		}
	}

	private boolean current() {
		return !closed && owner != null && DiscordManager.getJda() == owner;
	}

	void bot(TextChannel channel, String content, boolean wait) {
		if (channel == null || !current() || channel.getJDA() != owner) return;
		var action = channel.sendMessage(content).setAllowedMentions(allowedMentions());
		if (wait) action.complete();
		else action.queue();
	}

	void webhook(TextChannel channel, String username, String avatar, String content) {
		send(channel, username, avatar, content, null, null, RestAction.getDefaultFailure());
	}

	void webhookFile(TextChannel channel, String username, String avatar, String content, byte[] data, String name) {
		send(channel, username, avatar, content, data, name, RestAction.getDefaultFailure());
	}

	void webhookSync(TextChannel channel, String username, String avatar, String content) {
		send(channel, username, avatar, content, null, null, null);
	}

	void console(TextChannel channel, String username, String avatar, String content) {
		try {
			send(channel, username, avatar, content, null, null, _ -> consoleFailed = true);
		} catch (RuntimeException unavailable) {
			consoleFailed = true;
		}
	}

	boolean consoleFailed() {
		return consoleFailed;
	}

	private void send(TextChannel channel, String username, String avatar, String content,
	                  byte[] data, String name, Consumer<? super Throwable> onFailure) {
		if (!current() || channel.getJDA() != owner) return;
		String id = channel.getId();
		Webhook hook = resolve(channel);
		if (!current()) return;
		try {
			var action = hook.sendMessage(content).setUsername(username).setAvatarUrl(avatar).setAllowedMentions(allowedMentions());
			if (data != null) action.addFiles(FileUpload.fromData(data, name));
			if (onFailure == null) {
				action.complete();
			} else {
				action.queue(null, failure -> {
					webhooks.remove(id, hook);
					onFailure.accept(failure);
				});
			}
		} catch (RuntimeException e) {
			webhooks.remove(id, hook);
			throw e;
		}
	}

	private Webhook resolve(TextChannel channel) {
		String id = channel.getId();
		Webhook cached = webhooks.get(id);
		if (cached != null) return cached;
		var hooks = channel.retrieveWebhooks().complete();
		if (!current()) throw new RejectedExecutionException("Discord session closed");
		Webhook resolved = hooks.stream().filter(hook -> "DMCC Webhook".equals(hook.getName())).filter(hook -> {
			User creator = hook.getOwnerAsUser();
			return creator != null && creator.getId().equals(owner.getSelfUser().getId());
		}).findFirst().orElseGet(() -> channel.createWebhook("DMCC Webhook").complete());
		webhooks.put(id, resolved);
		return resolved;
	}

	private static List<Message.MentionType> allowedMentions() {
		var types = new ArrayList<Message.MentionType>();
		for (JsonNode node : ConfigManager.getConfigNode("discord.allow_mentions")) {
			switch (node.asString()) {
				case "everyone" -> {
					types.add(Message.MentionType.EVERYONE);
					types.add(Message.MentionType.HERE);
				}
				case "users" -> types.add(Message.MentionType.USER);
				case "roles" -> types.add(Message.MentionType.ROLE);
			}
		}
		return types;
	}

	@Override
	public void close() {
		ExecutorServiceUtils.shutdownAnExecutor(events);
		closed = true;
		webhooks.clear();
	}
}
