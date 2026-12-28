package com.xujiayao.discord_mc_chat.server.message;

import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class MessageTimingTest {
	@Test
	void localClockAndLanguageAreInputsRatherThanGlobalState() {
		var en = new MessageParserCommon.Timing(Locale.UK, ZoneId.of("UTC"), 121, true);
		var zh = new MessageParserCommon.Timing(Locale.CHINA, ZoneId.of("Asia/Shanghai"), 121, true);
		var tokens = List.of(new TextSegment("<t:1:R> <t:181:R> <t:1:T>"));
		assertEquals("[2 minutes ago] [in 1 minute] [00:00:01]",
				TextSegment.toPlainText(MessageParserCommon.splitSegmentsByTimestamp(tokens, en)));
		assertEquals("[2分钟前] [1分钟后] [08:00:01]",
				TextSegment.toPlainText(MessageParserCommon.splitSegmentsByTimestamp(tokens, zh)));
		TextSegment bad = new TextSegment("<t:9999999999999999999999:T>");
		assertSame(bad, MessageParserCommon.splitSegmentsByTimestamp(List.of(bad), en).getFirst());
	}
}
