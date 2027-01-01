package com.xujiayao.discord_mc_chat;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class BuildInfoTest {
	private static final String ID = "abcd0123" + "a".repeat(32);

	private static BuildInfo read(String content) throws IOException {
		return BuildInfo.read(new ByteArrayInputStream(content.getBytes(StandardCharsets.US_ASCII)));
	}

	@Test void displaysOnlyEightDigitsButComparesFullIdentity() throws IOException {
		var clean = read("git.commit=" + ID + "\ngit.dirty=false\n");
		var dirty = read("git.commit=" + ID + "\ngit.dirty=true\n");
		assertEquals(ID, clean.commit());
		assertEquals("abcd0123", clean.label());
		assertEquals("abcd0123-dirty", dirty.label());
		assertTrue(clean.differsFrom(dirty));
		assertTrue(clean.differsFrom(new BuildInfo("abcd0123" + "b".repeat(32), false)));
		assertFalse(clean.differsFrom(new BuildInfo(ID.toUpperCase(), false)));
		assertEquals("ffffffff", new BuildInfo("f".repeat(64), false).label());
	}

	@Test void missingOrUntrustedDataNeverClaimsAMatchOrPrintsRawInput() throws IOException {
		assertEquals(BuildInfo.UNKNOWN, BuildInfo.read(null));
		assertEquals(BuildInfo.UNKNOWN, read("git.commit=" + ID));
		assertEquals(BuildInfo.UNKNOWN, read("git.commit=" + ID + "\ngit.dirty=oops"));
		for (String value : new String[]{null, "", "deadbeef", ID + "\n", "${commit}", "@everyone", "a".repeat(41)}) {
			var unknown = new BuildInfo(value, true);
			assertEquals("unknown", unknown.label());
			assertFalse(unknown.differsFrom(new BuildInfo(ID, false)));
			assertFalse(new BuildInfo(ID, true).differsFrom(unknown));
		}
	}

	@Test void generatedResourceAndVersionAreSeparate() throws IOException {
		try (var in = BuildInfo.class.getResourceAsStream("/dmcc_build.properties")) {
			assertNotNull(in);
			String resource = new String(in.readAllBytes(), StandardCharsets.US_ASCII);
			assertEquals("git.commit=" + Constants.GIT_COMMIT + "\ngit.dirty=" + Constants.BUILD.dirty(),
					resource.replace("\r\n", "\n").strip());
		}
		assertFalse(Constants.VERSION.contains("("));
		assertEquals(Constants.VERSION + " (" + Constants.BUILD.label() + ")", Constants.VERSION_DISPLAY);
	}
}
