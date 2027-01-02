package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import com.xujiayao.discord_mc_chat.server.message.MinecraftMessageParser;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Maps styled segments back onto editable Minecraft text nodes.
 *
 * @author Xujiayao
 */
record LocalBodyText(List<Run> runs) {
	/** A span of literal text with its inherited style. */
	record Run(String text, Style style) {
	}

	/**
	 * Never treat a cut through a word as the beginning/end of a new token. In particular,
	 * neither a split URL nor an already styled prefix of a username may create a mention.
	 * Keep those fragments verbatim and still parse separate, unambiguous words.
	 */
	static LocalBodyText parse(String text, boolean cutLeft, boolean cutRight, LocalRenderProfile profile, long now) {
		int start = 0;
		int end = text.length();
		if (cutLeft) {
			while (start < end && !Character.isWhitespace(text.charAt(start))) start++;
		}
		if (cutRight) {
			while (end > start && !Character.isWhitespace(text.charAt(end - 1))) end--;
		}
		if (start == end) return null;

		String input = text.substring(start, end);
		List<TextSegment> parsed = MinecraftMessageParser.parseLocal(input, profile, now);
		if (parsed.isEmpty()) return null;
		List<Run> runs = new ArrayList<>(parsed.size() + 2);
		if (start > 0) runs.add(new Run(text.substring(0, start), Style.EMPTY));
		boolean changed = false;
		for (TextSegment segment : parsed) {
			if (segment.text.isEmpty()) continue;
			Style style = styleOf(segment);
			changed |= !style.isEmpty();
			runs.add(new Run(segment.text, style));
		}
		if (!changed && TextSegment.toPlainText(parsed).equals(input)) return null;
		if (end < text.length()) runs.add(new Run(text.substring(end), Style.EMPTY));
		return runs.isEmpty() ? null : new LocalBodyText(List.copyOf(runs));
	}

	private static Style styleOf(TextSegment segment) {
		// Unset attributes inherit from the existing template, never explicitly clear them.
		Style style = Style.EMPTY;
		if (segment.color != null && !segment.color.isEmpty()) {
			style = style.withColor(TextColor.parseColor(segment.color).result().orElseThrow());
		}
		if (segment.bold) style = style.withBold(true);
		if (segment.italic) style = style.withItalic(true);
		if (segment.underlined) style = style.withUnderlined(true);
		if (segment.strikethrough) style = style.withStrikethrough(true);
		if (segment.obfuscated) style = style.withObfuscated(true);
		if (segment.clickUrl != null) {
			URI url = URI.create(segment.clickUrl);
			if (url.getHost() != null && url.getUserInfo() == null
					&& ("https".equalsIgnoreCase(url.getScheme()) || "http".equalsIgnoreCase(url.getScheme()))) {
				style = style.withClickEvent(new ClickEvent.OpenUrl(url));
			}
		}
		if (segment.hoverText != null && !segment.hoverText.isEmpty()) {
			style = style.withHoverEvent(new HoverEvent.ShowText(Component.literal(segment.hoverText)));
		}
		return style;
	}

	MutableComponent render(Style parent) {
		// Keep the old style on the parent so its unrelated siblings cannot inherit DMCC's style.
		MutableComponent copy = Component.empty().setStyle(parent);
		for (Run run : runs) copy.append(Component.literal(run.text).setStyle(run.style));
		return copy;
	}
}
