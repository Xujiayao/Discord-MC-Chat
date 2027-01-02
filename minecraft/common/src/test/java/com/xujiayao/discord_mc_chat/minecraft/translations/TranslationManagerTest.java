package com.xujiayao.discord_mc_chat.minecraft.translations;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises archive loading, precedence and translation fallback offline.
 *
 * @author Xujiayao
 */
class TranslationManagerTest {
	@TempDir Path root;

	@Test void directoriesRespectArchiveKindsAndKeepEarlierTranslations() throws IOException {
		archive("mod.jar", "{\"name\":\"mode\",\"action\":\"go\"}");
		archive("pack.zip", "{\"name\":\"resource\",\"detail\":\"message\"}");
		var entries = new HashMap<>(Map.of("name", "official"));
		assertTrue(TranslationManager.readArchives(root, "en_us", entries, true));
		assertEquals(Map.of("name", "official", "action", "go"), entries);
		assertTrue(TranslationManager.readArchives(root, "en_us", entries, false));
		assertEquals(Map.of("name", "official", "action", "go", "detail", "message"), entries);
	}

	@Test void corruptModDoesNotReportSuccessfulRefresh() throws IOException {
		archive("bad.jar", "{");
		archive("good.jar", "{\"name\":\"valid\"}");
		var entries = new HashMap<String, String>();
		assertFalse(TranslationManager.readArchives(root, "en_us", entries, true));
		assertEquals("valid", entries.get("name"));
	}

	@Test void absentKeyStillFormatsArguments() {
		assertEquals("A: B", TranslationManager.get("%1$s: %2$s", "A", "B"));
	}

	private void archive(String name, String json) throws IOException {
		try (var zip = new ZipOutputStream(Files.newOutputStream(root.resolve(name)))) {
			zip.putNextEntry(new ZipEntry("assets/example/lang/en_us.json"));
			zip.write(json.getBytes(StandardCharsets.UTF_8));
		}
	}
}
