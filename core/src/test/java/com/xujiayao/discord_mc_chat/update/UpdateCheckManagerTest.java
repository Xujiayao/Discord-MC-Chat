package com.xujiayao.discord_mc_chat.update;

import com.xujiayao.discord_mc_chat.Constants;
import org.junit.jupiter.api.Test;

import static com.xujiayao.discord_mc_chat.update.UpdateCheckManager.CheckStatus.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies offline release selection for unordered manifests.
 *
 * @author Xujiayao
 */
class UpdateCheckManagerTest {
	private static UpdateCheckManager.CheckResult check(String... versions) {
		var entries = Constants.JSON_MAPPER.createArrayNode();
		entries.addObject().put("version", "9.0.0").putArray("compatibility").add("26.3");
		for (String version : versions) {
			entries.addObject().put("version", version).putArray("compatibility").add("26.4.1");
		}
		return UpdateCheckManager.findNewestCompatibleRelease(entries, "26.4.1", "3.0.0-beta.3");
	}

	@Test void currentReleaseDoesNotMaskANewerOne() {
		for (var result : new UpdateCheckManager.CheckResult[]{
				check("3.0.0-beta.3", "3.0.0-beta.10", "3.0.0-beta.7"),
				check("3.0.0-beta.7", "3.0.0-beta.10", "3.0.0-beta.3")}) {
			assertEquals(AVAILABLE, result.status());
			assertEquals("3.0.0-beta.10", result.version());
		}
	}

	@Test void finalBeatsPrereleasesAndUnrelatedVersions() {
		assertEquals("3.0.0", check("3.0.0-beta.100", "3.0.0", "3.0.0-beta.3").version());
		assertEquals(UP_TO_DATE, check("3.0.0-beta.2", "3.0.0-beta.3").status());
		assertEquals(NO_COMPATIBLE, check("3.0.0-beta.2", "").status());
		assertEquals(NO_COMPATIBLE, check().status());
	}
}
