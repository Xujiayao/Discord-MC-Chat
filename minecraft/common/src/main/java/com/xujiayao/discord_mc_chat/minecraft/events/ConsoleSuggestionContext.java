package com.xujiayao.discord_mc_chat.minecraft.events;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * A {@link SuggestionContext} for a {@link CommandSourceStack} with no player behind it, mirroring vanilla's
 * {@code ServerPlayerSuggestionContext}, the only one the server provides.
 *
 * @author Xujiayao
 */
final class ConsoleSuggestionContext implements SuggestionContext {

	private final CommandSourceStack source;
	private final HolderLookup.Provider holderLookups;

	ConsoleSuggestionContext(CommandSourceStack source) {
		this.source = source;
		this.holderLookups = source.holderLookups().filterFeatures(source.enabledFeatures());
	}

	@Override
	public PermissionSet permissions() {
		return source.permissions();
	}

	@Override
	public Vec3 position() {
		return source.getPosition();
	}

	@Override
	public ServerLevel level() {
		return source.getLevel();
	}

	@Override
	public FeatureFlagSet enabledFeatures() {
		return source.enabledFeatures();
	}

	@Override
	public Entity entity() {
		return source.getEntity();
	}

	@Override
	public MinecraftServer server() {
		return source.getServer();
	}

	@Override
	public Collection<String> onlinePlayerNames() {
		return List.of(source.getServer().getPlayerNames());
	}

	@Override
	public Collection<String> allTeams() {
		return source.getServer().getScoreboard().getTeamNames();
	}

	@Override
	public Stream<Identifier> availableSounds() {
		return BuiltInRegistries.SOUND_EVENT.stream().map(SoundEvent::location);
	}

	@Override
	public Stream<Identifier> availablePostEffects() {
		return Stream.empty();
	}

	@Override
	public CompletableFuture<Suggestions> suggestObjectiveNames(CommandContext<?> context, SuggestionsBuilder builder) {
		return SuggestionContext.suggest(source.getServer().getScoreboard().getObjectiveNames(), builder);
	}

	@Override
	public CompletableFuture<Suggestions> customSuggestion(CommandContext<?> context) {
		return Suggestions.empty();
	}

	@Override
	public <E> CompletableFuture<Suggestions> suggestRegistryElements(CommandContext<?> context,
	                                                                  ResourceKey<? extends Registry<? extends E>> key,
	                                                                  SuggestionContext.ElementSuggestionType elements,
	                                                                  SuggestionsBuilder builder,
	                                                                  Predicate<E> filter) {
		HolderLookup.RegistryLookup<E> lookup = server().registryAccess().lookup(key).orElse(null);
		if (lookup == null) {
			lookup = source.holderLookups().lookup(key).orElse(null);
		}
		if (lookup == null) {
			return Suggestions.empty();
		}
		suggestRegistryElements(lookup, elements, builder, filter);
		return builder.buildFuture();
	}

	@Override
	public Set<ResourceKey<Level>> levels() {
		return source.getServer().levelKeys();
	}

	@Override
	public HolderLookup.Provider holderLookups() {
		return holderLookups;
	}
}
