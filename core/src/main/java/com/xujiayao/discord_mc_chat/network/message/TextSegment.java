package com.xujiayao.discord_mc_chat.network.message;

import com.xujiayao.discord_mc_chat.network.packets.EventPackets.DiscordRelayPacket;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * Describes a styled span of text and its optional Minecraft interactions.
 *
 * @author Xujiayao
 */
public final class TextSegment implements Serializable {

	@Serial
	private static final long serialVersionUID = 1L;

	public String text;

	public boolean bold;

	public boolean italic;

	public boolean underlined;

	public boolean strikethrough;

	public boolean obfuscated;

	/**
	 * The color of the text.
	 * <p>
	 * Accepts Minecraft named colors (e.g. "gold", "dark_gray") or hex color codes
	 * (e.g. "#3366CC"). A null or empty value means "inherit / default".
	 */
	public String color;

	/**
	 * An optional URL to open when the player clicks this segment.
	 * <p>
	 * When non-null, the segment should be rendered as a clickable link.
	 */
	public String clickUrl;

	public String hoverText;

	public TextSegment(String text) {
		this.text = text;
	}

	public TextSegment(String text, boolean bold, String color) {
		this.text = text;
		this.bold = bold;
		this.color = color;
	}

	/**
	 * Creates a copy of this segment carrying the given text, keeping every other field unchanged.
	 */
	public TextSegment copyWithText(String newText) {
		TextSegment copy = new TextSegment(newText);
		copy.bold = this.bold;
		copy.italic = this.italic;
		copy.underlined = this.underlined;
		copy.strikethrough = this.strikethrough;
		copy.obfuscated = this.obfuscated;
		copy.color = this.color;
		copy.clickUrl = this.clickUrl;
		copy.hoverText = this.hoverText;
		return copy;
	}

	public static String toPlainText(List<TextSegment> segments) {
		if (segments == null || segments.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		for (TextSegment segment : segments) {
			sb.append(segment == null ? "" : segment.toString());
		}
		return sb.toString();
	}

	@Override
	public String toString() {
		return text == null ? "" : text;
	}
}
