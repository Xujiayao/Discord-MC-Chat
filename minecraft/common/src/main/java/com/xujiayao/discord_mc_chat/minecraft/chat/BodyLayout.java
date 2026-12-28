package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.EntityTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A bounded, visit-order description of a component tree. Translation parameters, items, tooltips and
 * other nonliteral contents stay opaque. A shared empty root is never an identity token.
 */
final class BodyLayout {
	private static final int MAX_NODES = 256;
	private static final int MAX_DEPTH = 20;
	private static final int MAX_TEXT = 4096;
	private static final int MAX_RUNS = 512;
	private static final int MAX_OUTPUT = 16384;

	private record Part(ComponentContents contents, String literal, boolean locked, UUID entity) {
		boolean sameContent(Part other) {
			if (contents == other.contents) return true;
			if (literal != null) return literal.equals(other.literal);
			// A second decoration may recreate the same translation. Never flatten it or use it
			// to locate an edit; accept only the same key, fallback and simple argument values.
			if (!(contents instanceof TranslatableContents a) || !(other.contents instanceof TranslatableContents b)
					|| !a.getKey().equals(b.getKey()) || !Objects.equals(a.getFallback(), b.getFallback())) return false;
			Object[] left = a.getArgs(), right = b.getArgs();
			if (left.length != right.length || left.length > 32) return false;
			for (int i = 0; i < left.length; i++) {
				if (left[i] == right[i]) continue;
				if (!(left[i] instanceof String || left[i] instanceof Number || left[i] instanceof Boolean)
						|| !left[i].equals(right[i])) return false;
			}
			return true;
		}
	}

	private final List<Part> parts = new ArrayList<>();
	private final IdentityHashMap<ComponentContents, Integer> positions = new IdentityHashMap<>();
	private int nodes;
	private int chars;

	private BodyLayout() {
	}

	static BodyLayout read(Component root) {
		BodyLayout layout = new BodyLayout();
		return layout.visit(root, 0, false, null) && !layout.parts.isEmpty() ? layout : null;
	}

	private boolean visit(Component node, int depth, boolean locked, UUID entity) {
		if (!(node instanceof MutableComponent) || depth > MAX_DEPTH || ++nodes > MAX_NODES) return false;
		Style style = node.getStyle();
		locked |= style.getClickEvent() != null || style.getHoverEvent() != null
				|| style.getInsertion() != null || style.isObfuscated();
		if (style.getHoverEvent() != null) {
			entity = style.getHoverEvent() instanceof HoverEvent.ShowEntity show && show.entity().type == EntityTypes.PLAYER
					? show.entity().uuid : null;
		}

		ComponentContents contents = node.getContents();
		String text = contents instanceof PlainTextContents plain ? plain.text() : null;
		if (text != null && text.length() > MAX_TEXT - chars) return false;
		if (text != null) chars += text.length();
		if (text == null || !text.isEmpty()) {
			// A repeated payload can be a duplicate placeholder, not necessarily another body slot.
			if (positions.put(contents, parts.size()) != null) return false;
			parts.add(new Part(contents, text, locked, entity));
		}
		for (Component child : node.getSiblings()) {
			if (!visit(child, depth + 1, locked, entity)) return false;
		}
		return true;
	}

	/** Equal text alone never selects a template slot. This check only rejects divergent redecoration. */
	boolean agreesWith(BodyLayout approved) {
		if (approved == null || parts.size() != approved.parts.size()) return false;
		for (int i = 0; i < parts.size(); i++) {
			Part a = parts.get(i);
			Part b = approved.parts.get(i);
			if (a.locked != b.locked) return false;
			if (!a.sameContent(b)) return false;
		}
		return true;
	}

	/**
	 * Component.copy retains the immutable literal contents even when it changes the component object.
	 * Require the entire sequence once, in order, after the sender, ending at the end of the line. A
	 * copied prefix followed by some other message is not sufficient evidence of a body slot.
	 */
	boolean endsWithBody(BodyLayout body, BodyLayout sender, UUID author) {
		int offset = parts.size() - body.parts.size();
		if (offset <= 0 || !hasSenderBefore(offset, sender, author)) return false;
		for (int i = 0; i < body.parts.size(); i++) {
			Part slot = parts.get(offset + i);
			Part observed = body.parts.get(i);
			if (slot.contents != observed.contents || slot.locked != observed.locked) return false;
		}
		return true;
	}

	private boolean hasSenderBefore(int offset, BodyLayout sender, UUID author) {
		for (int i = 0; i < offset; i++) {
			if (author.equals(parts.get(i).entity)) return true;
		}
		if (sender == null) return false;
		Integer start = positions.get(sender.parts.getFirst().contents);
		if (start == null || start + sender.parts.size() > offset) return false;
		for (int i = 0; i < sender.parts.size(); i++) {
			if (parts.get(start + i).contents != sender.parts.get(i).contents) return false;
		}
		return true;
	}

	/**
	 * Negative check for an already correlated outgoing message, not a way to discover one. A formatter
	 * may recolor and reconstruct literals; only whole consecutive parts count, never a substring of a
	 * player name, hover text, translated argument, etc. This looser check is NOT used for editing.
	 */
	boolean containsBody(BodyLayout expected, UUID author, BodyLayout sender) {
		if (expected == null) return false;
		for (int start = 0; start <= parts.size() - expected.parts.size(); start++) {
			boolean match = true;
			for (int j = 0; j < expected.parts.size(); j++) {
				Part actual = parts.get(start + j);
				Part wanted = expected.parts.get(j);
				if ((author.equals(actual.entity) && !author.equals(wanted.entity))
						|| (sender != null && sender.positions.containsKey(actual.contents))
						|| !actual.sameContent(wanted)) {
					match = false;
					break;
				}
			}
			// An isolated word in a heading is not a body. A suffix can survive color stripping;
			// for an interior occurrence we also need the author's actual component before it.
			if (match && (start + expected.parts.size() == parts.size() || hasSenderBefore(start, sender, author))) return true;
		}
		return false;
	}

	private boolean cut(int right) {
		if (right <= 0 || right >= parts.size()) return false;
		String before = parts.get(right - 1).literal;
		String after = parts.get(right).literal;
		return (before == null || !Character.isWhitespace(before.charAt(before.length() - 1)))
				&& (after == null || !Character.isWhitespace(after.charAt(0)));
	}

	IdentityHashMap<ComponentContents, LocalBodyText> edits(LocalRenderProfile profile) {
		IdentityHashMap<ComponentContents, LocalBodyText> result = new IdentityHashMap<>();
		long now = Instant.now().getEpochSecond();
		int runs = 0;
		int output = 0;
		int brackets = 0;
		for (int i = 0; i < parts.size(); i++) {
			Part part = parts.get(i);
			String text = part.literal;
			if (text == null) continue;
			// A label can contain spaces. Trimming the two broken words alone would still allow an
			// apparent mention in the middle of a link whose label crosses component boundaries.
			boolean inLabel = brackets != 0;
			for (int j = 0; j < text.length(); j++) {
				if (text.charAt(j) == '[') brackets++;
				if (text.charAt(j) == ']' && brackets > 0) brackets--;
			}
			if (part.locked || inLabel || brackets != 0) continue;
			if (cut(i + 1) && text.contains("]")) continue;
			LocalBodyText edit = LocalBodyText.parse(text, cut(i), cut(i + 1), profile, now);
			if (edit == null) continue;
			for (LocalBodyText.Run run : edit.runs()) {
				if (++runs > MAX_RUNS || run.text().length() > MAX_OUTPUT - output) return new IdentityHashMap<>();
				output += run.text().length();
			}
			result.put(part.contents, edit);
		}
		return result;
	}

	/** Only call on the tree just inspected. Do not edit the shared children of a shallow copy. */
	static Component apply(Component root, IdentityHashMap<ComponentContents, LocalBodyText> edits) {
		LocalBodyText edit = edits.get(root.getContents());
		MutableComponent out = edit == null ? null : edit.render(root.getStyle());
		List<Component> children = root.getSiblings();
		for (int i = 0; i < children.size(); i++) {
			Component child = children.get(i);
			Component replacement = apply(child, edits);
			if (out == null && child != replacement) {
				out = MutableComponent.create(root.getContents()).setStyle(root.getStyle());
				for (int j = 0; j < i; j++) out.append(children.get(j));
			}
			if (out != null) out.append(replacement);
		}
		return out == null ? root : out;
	}
}
