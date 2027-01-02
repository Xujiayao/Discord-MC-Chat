package com.xujiayao.discord_mc_chat.server.linking;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager.LinkEntry;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager.LinkResult;
import com.xujiayao.discord_mc_chat.server.linking.LinkedAccountManager.ParsedLinks;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import tools.jackson.databind.DeserializationFeature;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static com.xujiayao.discord_mc_chat.Constants.JSON_MAPPER;
import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Owns both account indexes and serializes immutable snapshots to disk.
 *
 * @author Xujiayao
 */
final class LinkFile {
	private final Path file;
	private final Object lifecycle = new Object();
	private final Map<String, List<LinkEntry>> links = new LinkedHashMap<>();
	private final Map<String, String> owners = new HashMap<>();
	private Map<String, List<LinkEntry>> snapshot;
	private ScheduledExecutorService writer;
	private ScheduledFuture<?> pending;
	private long revision;
	private long saved;

	LinkFile(Path file) {
		this.file = file.toAbsolutePath();
	}

	boolean load() {
		synchronized (lifecycle) {
			if (!shutdown()) return false;
			ParsedLinks loaded;
			try {
				Files.createDirectories(file.getParent());
				if (Files.notExists(file)) Files.writeString(file, "{}", StandardOpenOption.CREATE_NEW);
				try (var input = Files.newBufferedReader(file)) {
					var data = JSON_MAPPER.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
							.with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(input);
					loaded = LinkedAccountManager.parseLinks(data);
				}
			} catch (IOException | RuntimeException failure) {
				LOGGER.error(I18nManager.getDmccTranslation("linking.manager.load_failed"), failure);
				return false;
			}
			int count;
			synchronized (this) {
				links.putAll(loaded.links());
				links.forEach((id, entries) -> entries.forEach(entry -> owners.put(entry.minecraftUuid(), id)));
				count = owners.size();
				snapshot = null;
				writer = Executors.newSingleThreadScheduledExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-DataSave"));
				if (loaded.migrated()) changed();
			}
			LOGGER.info(I18nManager.getDmccTranslation("linking.manager.loaded", count));
			return true;
		}
	}

	synchronized String owner(String uuid) {
		return owners.get(uuid);
	}

	synchronized List<LinkEntry> entries(String id) {
		return links.getOrDefault(id, List.of());
	}

	synchronized Map<String, List<LinkEntry>> snapshot() {
		// Entries are immutable; each change replaces the entire list for that account.
		if (snapshot == null) snapshot = Collections.unmodifiableMap(new LinkedHashMap<>(links));
		return snapshot;
	}

	synchronized LinkResult link(String id, LinkEntry entry, int limit) {
		if (writer == null) throw new IllegalStateException("Account storage is closed");
		if (owners.containsKey(entry.minecraftUuid())) return LinkResult.UUID_ALREADY_LINKED;
		var current = entries(id);
		if (limit > 0 && current.size() >= limit) return LinkResult.LIMIT_REACHED;
		var updated = new ArrayList<>(current);
		updated.add(entry);
		links.put(id, List.copyOf(updated));
		owners.put(entry.minecraftUuid(), id);
		changed();
		return LinkResult.SUCCESS;
	}

	synchronized void rename(String uuid, String name) {
		if (writer == null || name == null || name.isBlank()) return;
		String id = owners.get(uuid);
		if (id == null) return;
		var current = entries(id);
		for (int i = 0; i < current.size(); i++) {
			LinkEntry entry = current.get(i);
			if (!entry.minecraftUuid().equals(uuid)) continue;
			if (name.equals(entry.playerName())) return;
			var updated = new ArrayList<>(current);
			updated.set(i, new LinkEntry(uuid, name, entry.linkedAt()));
			links.put(id, List.copyOf(updated));
			changed();
			return;
		}
	}

	synchronized int unlinkUser(String id) {
		if (writer == null) return 0;
		var removed = links.remove(id);
		if (removed == null) return 0;
		removed.forEach(entry -> owners.remove(entry.minecraftUuid()));
		changed();
		return removed.size();
	}

	synchronized String unlinkPlayer(String uuid) {
		if (writer == null) return null;
		String id = owners.remove(uuid);
		if (id == null) return null;
		var remaining = entries(id).stream().filter(entry -> !entry.minecraftUuid().equals(uuid)).toList();
		if (remaining.isEmpty()) links.remove(id);
		else links.put(id, remaining);
		changed();
		return id;
	}

	// Mutations and writer scheduling share the index lock; I/O runs outside it.
	private void changed() {
		snapshot = null;
		revision++;
		if (pending == null) pending = writer.schedule(this::drain, 0, TimeUnit.SECONDS);
	}

	private void drain() {
		boolean success = flush();
		synchronized (this) {
			pending = null;
			if (writer != null && saved != revision) {
				pending = writer.schedule(this::drain, success ? 0 : 5, TimeUnit.SECONDS);
			}
		}
	}

	private boolean flush() {
		long target;
		Map<String, List<LinkEntry>> data;
		synchronized (this) {
			if (saved == revision) return true;
			target = revision;
			data = snapshot();
		}
		try {
			Path temp = Files.createTempFile(file.getParent(), "links-", ".tmp");
			try {
				JSON_MAPPER.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), data);
				Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} finally {
				Files.deleteIfExists(temp);
			}
		} catch (IOException | RuntimeException failure) {
			LOGGER.error(I18nManager.getDmccTranslation("linking.manager.save_failed"), failure);
			return false;
		}
		synchronized (this) {
			saved = target;
		}
		LOGGER.info(I18nManager.getDmccTranslation("linking.manager.saved"));
		return true;
	}

	/** Stop accepting changes, let an active write finish, then retry an unsaved revision once. */
	boolean shutdown() {
		synchronized (lifecycle) {
			ScheduledExecutorService previous;
			synchronized (this) {
				previous = writer;
				writer = null;
				if (pending != null) pending.cancel(false);
				pending = null;
			}
			if (previous != null) previous.close();
			if (!flush()) return false;
			synchronized (this) {
				links.clear();
				owners.clear();
				snapshot = null;
			}
			return true;
		}
	}
}
