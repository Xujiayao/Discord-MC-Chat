package com.xujiayao.discord_mc_chat.events;

import com.xujiayao.discord_mc_chat.config.I18nManager;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Dispatches events synchronously to subscribers of the exact event class.
 *
 * @author Xujiayao
 */
public final class EventManager {

	private static final ConcurrentHashMap<Class<?>, List<Consumer<?>>> handlers = new ConcurrentHashMap<>();

	private EventManager() {
	}

	public static <T> void register(Class<T> eventClass, Consumer<T> handler) {
		handlers.computeIfAbsent(eventClass, _ -> new CopyOnWriteArrayList<>()).add(handler);
	}

	/** Invokes exact-class subscribers in registration order on the caller's thread. Handler exceptions are isolated. */
	@SuppressWarnings("unchecked")
	public static <T> void post(T event) {
		List<Consumer<?>> eventHandlers = handlers.get(event.getClass());
		if (eventHandlers != null) {
			for (Consumer<?> handler : eventHandlers) {
				try {
					((Consumer<T>) handler).accept(event);
				} catch (Exception e) {
					LOGGER.error(I18nManager.getDmccTranslation("utils.events.handler_failed", event.getClass().getName()), e);
				}
			}
		}
	}
}
