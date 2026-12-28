package com.xujiayao.discord_mc_chat.server;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RenderProfilesTest {
	@Test
	void localConfigSwitchesAreIndependent() {
		for (int mask = 0; mask <= LocalRenderProfile.ALL; mask++) {
			var flags = LocalRenderProfile.plain(mask);
			var keys = new HashSet<String>();
			if (flags.markdown()) keys.add("markdown");
			if (flags.unicodeEmojis()) keys.add("unicode_emojis");
			if (flags.customEmojis()) keys.add("custom_emojis");
			if (flags.mentions()) keys.add("mentions");
			if (flags.hyperlinks()) keys.add("hyperlinks");
			if (flags.timestamps()) keys.add("timestamps");
			assertEquals(mask, RenderProfiles.mask(keys::contains));
		}
	}
}
