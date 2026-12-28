package com.xujiayao.discord_mc_chat.minecraft.chat;

import com.xujiayao.discord_mc_chat.minecraft.MinecraftTestBootstrap;
import com.xujiayao.discord_mc_chat.network.message.LocalRenderProfile;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.ChatTypeDecoration;
import net.minecraft.network.chat.ChatTypeDecoration.Parameter;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FilterMask;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MessageSignature;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.chat.Style;
import net.minecraft.world.entity.EntityTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BodyProjectorTest {
	private static final UUID AUTHOR = new UUID(0, 1);
	private static final String RAW = "ALIAS <t:1:T>";
	private static final String DISPLAY = "ALIAS [00:00:01]";

	@BeforeAll
	static void init() {
		MinecraftTestBootstrap.init();
	}

	private static BodyProjector projector() {
		return new BodyProjector(new LocalRenderProfile(LocalRenderProfile.ALL, "en_GB", "UTC", "Open",
				Map.of("test", new LocalRenderProfile.Alias("Alice", "#55AAFF")), Set.of("panel_cat")));
	}

	private static PlayerChatMessage input(Component component) {
		return PlayerChatMessage.unsigned(AUTHOR, "original").withUnsignedContent(component);
	}

	private static ChatType.Bound bind(String format, Component name) {
		var decoration = new ChatTypeDecoration(format, List.of(Parameter.SENDER, Parameter.CONTENT), Style.EMPTY);
		return new ChatType.Bound(Holder.direct(new ChatType(decoration, decoration)), name, Optional.empty());
	}

	@Test
	void displayPreservesSignedFieldsAndStylesWithoutMutatingOriginal() {
		var source = Component.literal("**B** @Test <t:1:T> [go](https://example.invalid) :panel_cat: 😘")
				.withStyle(ChatFormatting.ITALIC);
		var bare = input(source);
		var signed = new PlayerChatMessage(bare.link(), new MessageSignature(new byte[MessageSignature.BYTES]),
				bare.signedBody(), source, bare.filterMask());
		var view = projector();
		var display = view.display(signed);
		assertNotSame(signed, display);
		assertSame(signed.link(), display.link());
		assertSame(signed.signature(), display.signature());
		assertSame(signed.signedBody(), display.signedBody());
		assertSame(signed.filterMask(), display.filterMask());
		assertSame(source, signed.unsignedContent());
		assertTrue(source.getString().contains("@Test"));
		assertEquals("B [@Alice] [00:00:01] go :panel_cat: :kissing_heart:", display.decoratedContent().getString());
		Map<String, Style> runs = new HashMap<>();
		display.decoratedContent().visitUnbounded((style, text) -> {
			runs.put(text, style);
			return Optional.empty();
		}, Style.EMPTY);
		assertTrue(runs.get("B").isItalic());
		assertTrue(runs.get("B").isBold());
		assertFalse(runs.get("go").isBold());
		assertInstanceOf(ClickEvent.OpenUrl.class, runs.get("go").getClickEvent());
		assertEquals(0x55AAFF, runs.get("[@Alice]").getColor().getValue());
		assertEquals(0xFFFF55, runs.get(":panel_cat:").getColor().getValue());
		assertSame(display, view.display(display));
	}

	@Test
	void protectsExistingEventsTranslationsAndInheritedInteraction() {
		var label = Component.literal("@Test");
		var hover = Component.literal(RAW).withStyle(s -> s.withHoverEvent(new HoverEvent.ShowText(label)));
		var click = Component.empty().withStyle(s -> s.withClickEvent(new ClickEvent.OpenUrl(URI.create("https://example.invalid"))))
				.append(label);
		var item = Component.translatable("item.unknown", label);
		var root = Component.empty().append(hover).append(click).append(item).append(" " + RAW);
		var result = projector().display(input(root)).decoratedContent();
		assertNotSame(root, result);
		for (int i = 0; i < 3; i++) assertSame(root.getSiblings().get(i), result.getSiblings().get(i));
		assertEquals(" " + DISPLAY, result.getSiblings().getLast().getString());
		assertEquals(" " + RAW, root.getSiblings().getLast().getString());
	}

	@Test
	void splittingTokensAtStyleBoundariesDoesNotCreateNewSyntax() {
		for (String token : List.of("x@Test", "@TestMore", "https://example.invalid/@Test", ":panel_cat:", "<t:1:T>", "👩🏽‍💻")) {
			for (int i = 1; i < token.length(); i++) {
				if (Character.isLowSurrogate(token.charAt(i))) continue;
				var message = input(Component.literal(token.substring(0, i)).append(Component.literal(token.substring(i)).withStyle(ChatFormatting.BOLD)));
				assertSame(message, projector().display(message), token + ":" + i);
			}
		}
		var link = input(Component.literal("[visit ").append("@Test").append(" here](https://example.invalid/@Test)"));
		assertSame(link, projector().display(link));
		var mixed = input(Component.literal("x").append("@Test <t:1:T>"));
		assertEquals("x@Test [00:00:01]", projector().display(mixed).decoratedContent().getString());
	}

	@Test
	void plainNoOpFilteredAndUnboundedInputsAreUntouched() {
		var raw = PlayerChatMessage.unsigned(AUTHOR, RAW);
		assertSame(raw, new BodyProjector(LocalRenderProfile.plain(0)).display(raw));
		assertEquals(DISPLAY, projector().display(raw).decoratedContent().getString());
		var mask = new FilterMask(RAW.length());
		mask.setFiltered(0);
		var deep = Component.literal(RAW);
		for (int i = 0; i < 100; i++) deep = Component.empty().append(deep);
		for (var untouched : List.of(raw.filter(mask), raw.filter(FilterMask.FULLY_FILTERED), PlayerChatMessage.system(RAW),
				input(Component.literal("unchanged")), input(deep), input(Component.literal("x".repeat(5000) + RAW)))) {
			assertSame(untouched, projector().display(untouched));
		}
	}

	@Test
	void redecorationIsRecordedReadOnlyAndProjectedOncePerRecipient() {
		var view = projector();
		var name = Component.literal("Alice");
		var decorated = Component.literal(RAW);
		view.observe(decorated);
		view.sender(name);
		var original = input(Component.literal(RAW));
		assertSame(original, view.display(original));
		var prefix = Component.literal(RAW + " <").append(name.copy()).append("> ");
		var line = prefix.copy().append(decorated.copy().copy().withStyle(ChatFormatting.BOLD));
		var bound = bind("%s", line);
		assertTrue(view.isVisible(original, bound));
		assertSame(bound, view.project(bound, false), "do not recolor a colorless recipient's line");
		var first = view.project(bound);
		var second = view.project(bound);
		assertNotSame(first.name(), second.name());
		assertEquals(RAW + " <Alice> " + DISPLAY, first.decorate(original.decoratedContent()).getString());
		assertEquals(first, second);
		assertSame(line.getSiblings().getFirst(), first.name().getSiblings().getFirst());
		assertTrue(first.name().getSiblings().getLast().getStyle().isBold());
		assertEquals(RAW, decorated.getString());
		assertEquals(RAW, original.decoratedContent().getString());
		assertEquals(RAW + " <Alice> " + RAW, line.getString());
		assertSame(first, view.project(first));
	}

	@Test
	void vanillaEntityHoverCanIdentifySenderEvenIfDisplayNameWasRebuilt() {
		var decorated = Component.literal(RAW);
		var view = projector();
		view.observe(decorated);
		view.display(input(decorated));
		for (var id : List.of(AUTHOR, new UUID(0, 2))) {
			var show = new HoverEvent.ShowEntity(new HoverEvent.EntityTooltipInfo(EntityTypes.PLAYER, id, Component.literal("Alice")));
			var name = Component.literal("Alice").withStyle(s -> s.withHoverEvent(show));
			var line = bind("%1$s", Component.literal("<").append(name).append("> ").append(decorated.copy()));
			assertEquals("<Alice> " + (id.equals(AUTHOR) ? DISPLAY : RAW), view.project(line).name().getString());
		}
	}

	@Test
	void rejectsAmbiguousLayoutsAndMisleadingPrefixReuse() {
		var source = Component.literal(RAW);
		var name = Component.literal("Alice");
		var view = projector();
		view.observe(source);
		view.sender(name);
		view.display(input(source));
		var lines = new ArrayList<ChatType.Bound>();
		lines.add(bind("%s", Component.literal("header: ").append(source).append(" / hidden")));
		lines.add(bind("%s", Component.literal("header: ").append(source)));
		lines.add(bind("%s", name.copy().append(source).append(" / hidden")));
		lines.add(bind("%s", name.copy().append(source).append(" / ").append(source.copy())));
		lines.add(bind("%s", name.copy().append(Component.literal(RAW))));
		lines.add(bind("%s", name.copy().append(source).withStyle(s -> s.withInsertion("keep"))));
		lines.add(bind("%2$s", name.copy().append(source)));
		lines.add(bind("chat.type.text", name.copy().append(source)));
		lines.add(bind("%s", name.copy().append(source)).withTargetName(Component.literal("target")));
		for (var line : lines) assertSame(line, view.project(line));
		for (var extra : List.of(source, Component.literal("unrelated"))) {
			var nested = projector();
			nested.observe(extra);
			nested.observe(source);
			nested.sender(name);
			nested.display(input(source));
			var line = bind("%s", name.copy().append(source));
			assertSame(line, nested.project(line));
		}
	}

	@Test
	void aNameOrHeaderAloneIsNotEvidenceOfDeliveryEvenWithParsingDisabled() {
		var view = new BodyProjector(LocalRenderProfile.plain(0));
		var name = Component.literal("Alice");
		var original = input(Component.literal("Alice"));
		view.sender(name);
		assertSame(original, view.display(original));
		assertFalse(view.isVisible(original, bind("%s", Component.literal("[T] ").append(name.copy()))));
		assertFalse(view.isVisible(original, bind("%s", Component.literal("[heading] ").append(original.decoratedContent()).append(" / hidden"))));
		assertFalse(view.isVisible(original.withUnsignedContent(name.copy().append(" / hidden")), bind("chat.type.text", name)));
		assertTrue(view.isVisible(original, bind("%s", name.copy().append(": ").append(original.decoratedContent()))));
	}

	@Test
	void redoingATranslationCanKeepItsMeaningWithoutSharingTheSameObject() {
		var sender = Component.literal("Alice");
		var initial = Component.translatable("item.minecraft.diamond").append(" " + RAW);
		var second = Component.translatable("item.minecraft.diamond").append(" " + RAW);
		var view = projector();
		view.sender(sender);
		view.observe(second);
		var original = input(initial);
		assertSame(original, view.display(original));
		var bound = bind("%s", sender.copy().append(": ").append(second));
		assertTrue(view.isVisible(original, bound));
		assertTrue(view.project(bound).name().getString().endsWith(DISPLAY));
		assertTrue(initial.getString().endsWith(RAW));
		var other = Component.translatable("item.minecraft.emerald").append(" " + RAW);
		assertFalse(view.isVisible(original, bind("%s", sender.copy().append(other))));
	}

	@Test
	void visibilityVetoRejectsEmptyAndReplacedBodiesNotMerelyRecoloring() {
		var view = projector();
		var original = input(Component.literal(RAW));
		var display = view.display(original);
		var name = Component.literal("Alice");
		var ordinary = bind("chat.type.text", name);
		assertTrue(view.isVisible(display, ordinary));
		assertFalse(view.isVisible(display.withUnsignedContent(Component.literal("redacted")), ordinary));
		assertFalse(view.isVisible(display.filter(FilterMask.FULLY_FILTERED), ordinary));
		assertFalse(view.isVisible(display, bind("%s", Component.empty())));
		assertFalse(view.isVisible(display, bind("%s", name)));
		assertTrue(view.isVisible(original, bind("%s", name.copy().append(Component.literal(RAW)))));
		var rebuilt = Component.literal("12:34 ").append(name).append(": ");
		display.decoratedContent().visitUnbounded((style, text) -> {
			if (!text.isEmpty()) rebuilt.append(Component.literal(text).withStyle(ChatFormatting.GRAY));
			return Optional.empty();
		}, Style.EMPTY);
		assertTrue(view.isVisible(display.withUnsignedContent(rebuilt), bind("%2$s", name)));
	}
}
