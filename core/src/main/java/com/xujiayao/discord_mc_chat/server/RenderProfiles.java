package com.xujiayao.discord_mc_chat.server;

import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets.ProfileUpdate;
import com.xujiayao.discord_mc_chat.server.discord.CachedChatDirectory;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;

import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Refreshes the hub's display snapshot independently of game server login.
 *
 * @author Xujiayao
 */
final class RenderProfiles {
	private static final LocalRenderProfile DISABLED = LocalRenderProfile.plain(0);
	private static volatile LocalRenderProfile current = DISABLED;
	private static ScheduledExecutorService worker;

	private RenderProfiles() {
	}

	static LocalRenderProfile current() {
		return current;
	}

	static int mask(Predicate<String> enabled) {
		int bits = 0;
		if (enabled.test("markdown")) bits |= LocalRenderProfile.MARKDOWN;
		if (enabled.test("unicode_emojis")) bits |= LocalRenderProfile.UNICODE_EMOJIS;
		if (enabled.test("custom_emojis")) bits |= LocalRenderProfile.CUSTOM_EMOJIS;
		if (enabled.test("mentions")) bits |= LocalRenderProfile.MENTIONS;
		if (enabled.test("hyperlinks")) bits |= LocalRenderProfile.HYPERLINKS;
		if (enabled.test("timestamps")) bits |= LocalRenderProfile.TIMESTAMPS;
		return bits;
	}

	static synchronized void start() {
		stop();
		int mask = mask(key -> ConfigManager.getBoolean("message_parsing.minecraft_local." + key, false));
		var settings = new LocalRenderProfile(mask, I18nManager.getLanguage(), ZoneId.systemDefault().getId(),
				I18nManager.getDmccTranslation("discord.message_parser.click_to_open_link"), Map.of(), Set.of());
		current = settings;
		if (!settings.mentions() && !settings.customEmojis()) return;

		var generation = Executors.newSingleThreadScheduledExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-ChatProfile"));
		worker = generation;
		generation.scheduleWithFixedDelay(() -> refresh(generation, settings), 0, 30, TimeUnit.SECONDS);
	}

	private static void refresh(ScheduledExecutorService generation, LocalRenderProfile settings) {
		LocalRenderProfile next;
		try {
			next = CachedChatDirectory.snapshot(settings);
		} catch (RuntimeException e) {
			// Never keep serving old aliases when the cache cannot be rebuilt. An exception may
			// contain user data, so log only the failure type, not the message or stack trace.
			next = settings;
			LOGGER.warn(I18nManager.getDmccTranslation("server.render_profile_failed", e.getClass().getSimpleName()));
		}
		synchronized (RenderProfiles.class) {
			if (generation != worker) return; // A slow pre-reload task must not publish into a new hub.
			current = next;
			// Even unchanged directories need a heartbeat so an expired client can recover.
			try {
				NetworkManager.broadcastToClients(new ProfileUpdate(next));
			} catch (RuntimeException e) {
				// One bad channel must not suppress future scheduled refreshes.
				LOGGER.warn(I18nManager.getDmccTranslation("server.render_profile_send_failed", e.getClass().getSimpleName()));
			}
		}
	}

	static synchronized void stop() {
		if (worker != null) worker.shutdownNow();
		worker = null;
		current = DISABLED;
	}
}
