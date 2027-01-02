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
 * Tracks component contents in display order within bounded traversal and editing budgets.
 *
 * @author Xujiayao
 */
final class BodyLayout {
	private static final int MAX_NODES = 256;
	private static final int MAX_DEPTH = 20;
	private static final int MAX_TEXT = 4096;
	private static final int MAX_RUNS = 512;
	private static final int MAX_OUTPUT = 16384;

	/** A component payload with its text, editability and optional entity identity. */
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
	private boolean repeated;
	private boolean obfuscated;

	private BodyLayout() {
	}

	static BodyLayout read(Component root) {
		return read(root, null);
	}

	// Only the sender-slot visibility check may inspect repeated, observed body payloads.
	private static BodyLayout read(Component root, BodyLayout repeatable) {
		BodyLayout layout = new BodyLayout();
		return layout.visit(root, 0, false, null, repeatable) && !layout.parts.isEmpty() ? layout : null;
	}

	private boolean visit(Component node, int depth, boolean locked, UUID entity, BodyLayout repeatable) {
		if (!(node instanceof MutableComponent) || depth > MAX_DEPTH || ++nodes > MAX_NODES) return false;
		Style style = node.getStyle();
		obfuscated |= style.isObfuscated();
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
			if (positions.putIfAbsent(contents, parts.size()) != null) {
				if (repeatable == null || !repeatable.positions.containsKey(contents)) return false;
				repeated = true;
			}
			parts.add(new Part(contents, text, locked, entity));
		}
		for (Component child : node.getSiblings()) {
			if (!visit(child, depth + 1, locked, entity, repeatable)) return false;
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
		return hasNameBetween(0, offset, sender);
	}

	private boolean hasNameBetween(int from, int offset, BodyLayout sender) {
		if (sender == null) return false;
		Integer start = positions.get(sender.parts.getFirst().contents);
		if (start == null || start < from || start + sender.parts.size() > offset) return false;
		for (int i = 0; i < sender.parts.size(); i++) {
			if (parts.get(start + i).contents != sender.parts.get(i).contents) return false;
		}
		return true;
	}

	/** An already correlated player packet, never an edit plan or a source of relay text. */
	static boolean visibleSenderLine(Component root, BodyLayout approved, BodyLayout observed, BodyLayout sender, UUID author) {
		BodyLayout line = read(root, observed);
		if (line == null) return false;
		if (!line.repeated && line.containsBody(approved, author, sender)) return true;
		if (observed == null || line.obfuscated) return false;

		// Every occurrence of a tracked payload must belong to a whole, ordered copy.
		// Reject a partial reuse even if another copy ends the line.
		int first = -1, end = 0;
		for (int i = 0; i < line.parts.size();) {
			if (!observed.positions.containsKey(line.parts.get(i).contents)) {
				i++;
				continue;
			}
			if (first < 0) first = i;
			for (Part expected : observed.parts) {
				if (i == line.parts.size()) return false;
				Part actual = line.parts.get(i++);
				if (actual.contents != expected.contents || actual.locked != expected.locked
						|| !Objects.equals(actual.entity, expected.entity) || author.equals(actual.entity)
						|| (sender != null && sender.positions.containsKey(actual.contents))) return false;
			}
			end = i;
		}
		if (line.repeated) return end == line.parts.size() && line.hasSenderBefore(first, sender, author);
		if (first != 0) return false;
		// Leading body: the last substantive component must identify this author. Allow
		// closing punctuation such as '>', not another message after a quoted heading.
		int tail = line.parts.size();
		while (tail > end) {
			Part part = line.parts.get(tail - 1);
			if (part.locked || part.literal == null || !part.literal.chars().allMatch(c -> Character.isWhitespace(c)
					|| Character.getType(c) == Character.END_PUNCTUATION || c == '>')) break;
			tail--;
		}
		if (tail <= end) return false;
		Part last = line.parts.get(tail - 1);
		if (last.entity != null) return author.equals(last.entity);
		return sender != null && last.contents == sender.parts.getLast().contents
				&& line.hasNameBetween(end, tail, sender);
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
