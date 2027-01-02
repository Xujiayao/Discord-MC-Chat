package com.xujiayao.discord_mc_chat.minecraft.events;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.xujiayao.discord_mc_chat.Constants;
import com.xujiayao.discord_mc_chat.DMCC;
import com.xujiayao.discord_mc_chat.client.ChatSession;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.events.CoreEvents;
import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.minecraft.chat.ChatAttempt;
import com.xujiayao.discord_mc_chat.minecraft.commands.ConsoleCommands;
import com.xujiayao.discord_mc_chat.minecraft.commands.MinecraftCommands;
import com.xujiayao.discord_mc_chat.minecraft.linking.LoginGate;
import com.xujiayao.discord_mc_chat.minecraft.linking.PlayerFreezeManager;
import com.xujiayao.discord_mc_chat.minecraft.translations.TranslationManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.network.message.TextSegment;
import com.xujiayao.discord_mc_chat.network.packets.ChatPackets;
import com.xujiayao.discord_mc_chat.network.packets.CommandPackets.Link.RequestPacket;
import com.xujiayao.discord_mc_chat.network.packets.EventPackets.MinecraftEventPacket;
import com.xujiayao.discord_mc_chat.server.message.MinecraftMessageParser;
import com.xujiayao.discord_mc_chat.utils.SkinUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.ServerOpList;
import net.minecraft.server.players.ServerOpListEntry;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.gamerules.GameRules;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Routes Minecraft lifecycle events and chat between the game and DMCC.
 *
 * @author Xujiayao
 */
public final class MinecraftEventHandler {

	private static final String DEFAULT_MENTION_STYLE = "title";

	/**
	 * Resolved avatar identifiers (skin texture hash, or player name when no texture is available) per
	 * UUID + textures property value. Bounded: dropped as a whole once the cap is reached.
	 */
	private static final int MAX_SKIN_HASH_CACHE_ENTRIES = 512;
	private static final Map<String, String> SKIN_HASH_CACHE = new ConcurrentHashMap<>();

	private static volatile MinecraftServer serverInstance;
	private static volatile ConsoleCommands console;
	private static MinecraftServerInfo serverInfo;
	private static MinecraftServer opsServerCache;
	private static RegistryOps<JsonElement> opsCache;

	private MinecraftEventHandler() {
	}

	public static void init() {
		ConsoleCommands.register(() -> console);
		EventManager.register(MinecraftEvents.ServerStarted.class, event -> {
			serverInstance = event.minecraftServer();
			console = new ConsoleCommands(serverInstance);

			Map<String, String> placeholders = Map.of();
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.SERVER_STARTED, placeholders));

			serverInfo = new MinecraftServerInfo(serverInstance);
			serverInfo.start();

			TranslationManager.setServer(event.minecraftServer());
			TranslationManager.init();
		});

		EventManager.register(MinecraftEvents.ServerStopping.class, _ -> {
			if (console != null) {
				console.close();
				console = null;
			}
			if (serverInfo != null) {
				serverInfo.close();
				serverInfo = null;
			}
			Map<String, String> placeholders = Map.of();
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.SERVER_STOPPING, placeholders));
		});

		EventManager.register(MinecraftEvents.ServerStopped.class, _ -> {
			ChatAttempt.clearNotices();
			PlayerFreezeManager.clear();
			DMCC.shutdown();
			serverInstance = null;
			opsServerCache = null;
			opsCache = null;
			SKIN_HASH_CACHE.clear();
		});

		EventManager.register(MinecraftEvents.PlayerJoin.class, event -> {
			// Nobody can be held the moment they join, so any leftover of an earlier freeze (the
			// invulnerable flag travels with the player data) is dropped first
			PlayerFreezeManager.repairOnJoin(event.serverPlayer());

			Map<String, String> placeholders = Map.of(
					"player_name", event.serverPlayer().getName().getString(),
					"display_name", event.serverPlayer().getDisplayName().getString()
			);
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.PLAYER_JOIN, placeholders));

			// Account linking check: routed via network packet
			String playerUuid = event.serverPlayer().getStringUUID();
			String playerName = event.serverPlayer().getName().getString();
			NetworkManager.sendPacketToServer(new RequestPacket(playerUuid, playerName, true));
		});

		EventManager.register(MinecraftEvents.PlayerQuit.class, event -> {
			// The decision is taken again on the next join, so a leaving player is never remembered
			PlayerFreezeManager.unfreeze(event.serverPlayer());

			Map<String, String> placeholders = Map.of(
					"player_name", event.serverPlayer().getName().getString(),
					"display_name", event.serverPlayer().getDisplayName().getString()
			);
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.PLAYER_QUIT, placeholders));
		});

		EventManager.register(MinecraftEvents.PlayerDie.class, event -> {
			Map<String, String> placeholders = Map.of(
					"player_name", event.serverPlayer().getName().getString(),
					"display_name", event.serverPlayer().getDisplayName().getString(),
					"death_message", TranslationManager.get(event.serverPlayer().getCombatTracker().getDeathMessage())
			);
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.PLAYER_DIE, placeholders));
		});

		EventManager.register(MinecraftEvents.PlayerAdvancement.class, event -> {
			DisplayInfo displayInfo = event.advancementHolder().value().display().orElse(null);
			if (displayInfo != null
					&& displayInfo.announceToChat()
					&& event.advancementProgress().isDone()
					&& event.serverPlayer().level().getGameRules().get(GameRules.SHOW_ADVANCEMENT_MESSAGES)) {
				String type = switch (displayInfo.type()) {
					case TASK -> "task";
					case CHALLENGE -> "challenge";
					case GOAL -> "goal";
				};

				Map<String, String> placeholders = Map.of(
						"type", type,
						"player_name", event.serverPlayer().getName().getString(),
						"display_name", event.serverPlayer().getDisplayName().getString(),
						"title", TranslationManager.get(displayInfo.title()),
						"description", TranslationManager.get(displayInfo.description())
				);

				NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.PLAYER_ADVANCEMENT, placeholders));
			}
		});

		EventManager.register(MinecraftEvents.PlayerChangeGameMode.class, event -> {
			Map<String, String> placeholders = Map.of(
					"player_name", event.serverPlayer().getName().getString(),
					"display_name", event.serverPlayer().getDisplayName().getString(),
					"mode", TranslationManager.get(event.gameType().getLongDisplayName())
			);
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.PLAYER_CHANGE_GAME_MODE, placeholders));
		});

		EventManager.register(MinecraftEvents.PlayerChat.class, event -> {
			var player = event.serverPlayer();
			String content = event.approvedBody();
			if (content.isBlank()) return;
			if (!event.session().publish()) {
				var tokens = MinecraftMessageParser.notificationTokens(content, event.session().rendering());
				if (!tokens.isEmpty()) ChatSession.lookup(event.session(), new ChatPackets.MentionLookup(event.id(), player.getDisplayName().getString(), tokens));
				return;
			}
			ChatSession.submit(event.session(), new ChatPackets.PublicPlayerChat(event.id(), event.session().route(), player.getUUID(),
					player.getName().getString(), player.getDisplayName().getString(), playerAvatarIdentifier(player), content));
		});

		EventManager.register(ChatPackets.SourceMentionNotice.class, notice -> {
			var server = serverInstance;
			if (server == null) return;
			server.execute(() -> ChatAttempt.notifyVisible(notice, player -> sendMentionNotification(player,
					Component.literal(notice.text).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD), notice.style)));
		});

		EventManager.register(MinecraftEvents.PlayerCommand.class, event -> {
			Map<String, String> placeholders = Map.of(
					"player_uuid", event.serverPlayer().getStringUUID(),
					"player_name", event.serverPlayer().getName().getString(),
					"display_name", event.serverPlayer().getDisplayName().getString(),
					"player_textures", playerAvatarIdentifier(event.serverPlayer()),
					"command", "/" + event.command()
			);
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.PLAYER_COMMAND, placeholders));
		});

		EventManager.register(MinecraftEvents.SourceSay.class, event -> {
			Map<String, String> placeholders = Map.of(
					"player_uuid", event.commandContext().getSource().getEntity() instanceof ServerPlayer player ? player.getStringUUID() : "",
					"player_name", event.commandContext().getSource().getTextName(),
					"display_name", event.commandContext().getSource().getDisplayName().getString(),
					"player_textures", playerAvatarIdentifier(event.commandContext().getSource()),
					"message", TranslationManager.get(event.playerChatMessage().decoratedContent())
			);
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.SOURCE_SAY, placeholders));
		});

		EventManager.register(MinecraftEvents.SourceTellRaw.class, event -> {
			Map<String, String> placeholders = Map.of(
					"player_uuid", event.commandContext().getSource().getEntity() instanceof ServerPlayer player ? player.getStringUUID() : "",
					"player_name", event.commandContext().getSource().getTextName(),
					"display_name", event.commandContext().getSource().getDisplayName().getString(),
					"message", TranslationManager.get(event.component()),
					"component_json", serializeComponent(event.component())
			);
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.SOURCE_TELL_RAW, placeholders));
		});

		EventManager.register(MinecraftEvents.SourceMsg.class, event -> {
			Map<String, String> placeholders = Map.of(
					"player_uuid", event.commandContext().getSource().getEntity() instanceof ServerPlayer player ? player.getStringUUID() : "",
					"player_name", event.commandContext().getSource().getTextName(),
					"display_name", event.commandContext().getSource().getDisplayName().getString(),
					"player_textures", playerAvatarIdentifier(event.commandContext().getSource()),
					"message", TranslationManager.get(event.playerChatMessage().decoratedContent())
			);
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.SOURCE_MSG, placeholders));
		});

		EventManager.register(MinecraftEvents.SourceMe.class, event -> {
			Map<String, String> placeholders = Map.of(
					"player_name", event.commandContext().getSource().getTextName(),
					"display_name", event.commandContext().getSource().getDisplayName().getString(),
					"player_textures", playerAvatarIdentifier(event.commandContext().getSource()),
					"action", TranslationManager.get(event.playerChatMessage().decoratedContent())
			);
			NetworkManager.sendPacketToServer(new MinecraftEventPacket(MinecraftEventPacket.MessageType.SOURCE_ME, placeholders));
		});

		EventManager.register(MinecraftEvents.CommandRegister.class, event -> {
			MinecraftCommands.register(event.dispatcher());
		});

		EventManager.register(MinecraftEvents.ReloadResources.class, _ -> {
			TranslationManager.init();
		});

		// ===== Account Linking Response Events =====

		EventManager.register(CoreEvents.LinkCodeResponseEvent.class, event -> {
			// A player who is still logging in has no ServerPlayer yet: the answer releases the login
			// that is waiting for it, and must not be looked up in the player list
			if (LoginGate.onResponse(event)) {
				return;
			}

			if (serverInstance == null) return;

			serverInstance.execute(() -> {
				try {
					UUID uuid = UUID.fromString(event.playerUuid());
					ServerPlayer player = serverInstance.getPlayerList().getPlayer(uuid);
					if (player != null) {
						if (event.alreadyLinked()) {
							// A join check stays silent: the player did not ask for anything, and
							// there is nothing for them to do about an existing link.
							if (!event.joinCheck()) {
								player.sendSystemMessage(buildAlreadyLinkedMessage(event.discordName()));
							}
						} else if (event.code() != null) {
							holdUnlinkedPlayer(player, event.code(), event.joinCheck());
						}
					}
				} catch (Exception ignored) {
				}
			});
		});

		EventManager.register(CoreEvents.UnlinkResponseEvent.class, event -> {
			if (serverInstance == null) return;

			serverInstance.execute(() -> {
				try {
					UUID uuid = UUID.fromString(event.playerUuid());
					ServerPlayer player = serverInstance.getPlayerList().getPlayer(uuid);
					if (player != null) {
						if (event.success()) {
							player.sendSystemMessage(Component.literal(
									I18nManager.getDmccTranslation("commands.unlink.success_minecraft", event.discordName())));
						} else {
							player.sendSystemMessage(Component.literal(
									I18nManager.getDmccTranslation("commands.unlink.not_linked")));
						}
					}
				} catch (Exception ignored) {
				}
			});
		});

		// ===== Account Linking State Pushes =====

		EventManager.register(CoreEvents.LinkStateEvent.class, event -> {
			if (serverInstance == null) return;

			serverInstance.execute(() -> {
				try {
					UUID uuid = UUID.fromString(event.playerUuid());
					ServerPlayer player = serverInstance.getPlayerList().getPlayer(uuid);
					// Only a successful link releases a player: being unlinked while playing never
					// freezes or kicks anyone, the next join takes care of that.
					if (player != null && event.linked()) {
						if (PlayerFreezeManager.isFrozen(player)) {
							PlayerFreezeManager.unfreeze(player);
							player.sendSystemMessage(Component.literal(
									I18nManager.getDmccTranslation("linking.require_linking.released")));
						}
					}
				} catch (Exception ignored) {
				}
			});
		});

		// ===== OP Level Sync =====

		EventManager.register(CoreEvents.OpSyncEvent.class, event -> {
			if (serverInstance == null) return;

			serverInstance.execute(() -> {
				try {
					PlayerList playerList = serverInstance.getPlayerList();
					ServerOpList opList = playerList.getOps();

					Map<UUID, Integer> currentOpLevels = new HashMap<>();
					for (ServerOpListEntry entry : opList.getEntries()) {
						try {
							NameAndId user = entry.getUser();
							if (user == null) continue;
							// id() already is the UUID; the previous String round trip only added a
							// per-entry parse and a failure mode for non-canonical UUID strings
							UUID uuid = user.id();
							int level = entry.permissions().level().id();
							if (level >= 0) currentOpLevels.put(uuid, level);
						} catch (Exception ignored) {
						}
					}

					// Non-positive levels are never added, so the de-op loop below removes them
					Map<UUID, Integer> desiredOpLevels = new HashMap<>();
					for (Map.Entry<String, Integer> e : event.opLevels().entrySet()) {
						int level = e.getValue();
						if (level <= 0) continue;
						try {
							desiredOpLevels.put(UUID.fromString(e.getKey()), level);
						} catch (Exception ignored) {
						}
					}

					// Equal maps: skip both save and permission update
					if (currentOpLevels.equals(desiredOpLevels)) {
						return;
					}

					boolean changed = false;

					// De-op users that are opped but not desired
					for (ServerOpListEntry entry : new ArrayList<>(opList.getEntries())) {
						NameAndId user = entry.getUser();
						if (user == null) continue;
						try {
							UUID uuid = user.id();
							if (!desiredOpLevels.containsKey(uuid)) {
								playerList.deop(user);
								changed = true;
							}
						} catch (Exception ignored) {
						}
					}

					// Add/update desired OP entries
					for (Map.Entry<UUID, Integer> e : desiredOpLevels.entrySet()) {
						UUID uuid = e.getKey();
						int level = e.getValue();
						Optional<NameAndId> nameAndIdOpt = serverInstance.services().nameToIdCache().get(uuid);
						if (nameAndIdOpt.isEmpty()) {
							// An OP entry needs a name, so this account previously kept its old level with no
							// trace at all; the player stays unsynced until the next successful sync
							LOGGER.warn(I18nManager.getDmccTranslation("minecraft.events.op_sync_unknown_player", level, uuid));
							continue;
						}
						NameAndId nameAndId = nameAndIdOpt.get();
						Integer currentLevel = currentOpLevels.get(uuid);
						if (currentLevel != null && currentLevel == level) {
							continue;
						}
						opList.add(new ServerOpListEntry(nameAndId, LevelBasedPermissionSet.forLevel(PermissionLevel.byId(level)), opList.canBypassPlayerLimit(nameAndId)));
						changed = true;
					}

					if (changed) {
						try {
							opList.save();
						} catch (Exception ignored) {
						}

						// Online players only, and only when the OP list was modified
						for (ServerPlayer player : playerList.getPlayers()) {
							playerList.sendPlayerPermissionLevel(player);
						}
					}
				} catch (Exception ignored) {
				}
			});
		});

		EventManager.register(CoreEvents.DiscordChatMessageEvent.class, event -> {
			if (serverInstance == null) return;

			serverInstance.execute(() -> {
				PlayerList playerList = serverInstance.getPlayerList();
				broadcastReplyAndMain(playerList, event.replySegments(), event.segments());
				sendMentionNotifications(playerList, event.mentionNotificationText(), event.mentionNotificationStyle(),
						event.mentionEveryone(), event.mentionedPlayerUuids());
			});
		});

		EventManager.register(CoreEvents.DiscordCommandEvent.class, event -> {
			if (serverInstance == null) return;

			serverInstance.execute(() -> broadcast(serverInstance.getPlayerList(), buildComponentFromSegments(event.segments())));
		});

		EventManager.register(CoreEvents.DiscordReactionEvent.class, event -> {
			if (serverInstance == null) return;

			serverInstance.execute(() -> {
				PlayerList playerList = serverInstance.getPlayerList();
				broadcastReplyAndMain(playerList, event.replySegments(), event.segments());
			});
		});

		EventManager.register(CoreEvents.DiscordEditEvent.class, event -> {
			if (serverInstance == null) return;

			serverInstance.execute(() -> {
				PlayerList playerList = serverInstance.getPlayerList();

				// Order matters: reply, then edit notification, then edited message content
				broadcastReplyAndMain(playerList, event.replySegments(), event.segments());

				if (event.editedMessageSegments() != null && !event.editedMessageSegments().isEmpty()) {
					broadcast(playerList, buildComponentFromSegments(event.editedMessageSegments()));
				}
			});
		});

		EventManager.register(CoreEvents.DiscordDeleteEvent.class, event -> {
			if (serverInstance == null) return;

			serverInstance.execute(() -> {
				PlayerList playerList = serverInstance.getPlayerList();
				broadcastReplyAndMain(playerList, event.replySegments(), event.segments());
			});
		});

		EventManager.register(CoreEvents.MinecraftRelayMessageEvent.class, event -> {
			var server = serverInstance;
			if (server == null) return;
			var origin = ChatSession.current();
			long arrived = System.nanoTime();

			server.execute(() -> {
				if (server != serverInstance || !origin.isCurrent()) return;
				PlayerList playerList = server.getPlayerList();
				Component component;
				if (event.componentJson() != null && !event.componentJson().isBlank()) {
					Component nativeComponent = deserializeComponent(event.componentJson());
					if (nativeComponent != null && event.componentPlaceholder() != null && !event.componentPlaceholder().isBlank()) {
						component = buildComponentFromSegmentsReplacingPlaceholder(event.segments(), event.componentPlaceholder(), nativeComponent);
					} else
						component = Objects.requireNonNullElseGet(nativeComponent, () -> buildComponentFromSegments(event.segments()));
				} else {
					component = buildComponentFromSegments(event.segments());
				}

				broadcast(playerList, component);
				if (origin.live() && System.nanoTime() - arrived < TimeUnit.SECONDS.toNanos(5)) {
					sendMentionNotifications(playerList, event.mentionNotificationText(), event.mentionNotificationStyle(),
							event.mentionEveryone(), event.mentionedPlayerUuids());
				}
			});
		});
	}

	private static void broadcast(PlayerList playerList, Component component) {
		for (ServerPlayer player : playerList.getPlayers()) {
			player.sendSystemMessage(component);
		}
	}

	// Reply (when present) is sent before the main component
	private static void broadcastReplyAndMain(PlayerList playerList, List<TextSegment> replySegments, List<TextSegment> mainSegments) {
		if (replySegments != null && !replySegments.isEmpty()) {
			broadcast(playerList, buildComponentFromSegments(replySegments));
		}
		broadcast(playerList, buildComponentFromSegments(mainSegments));
	}

	// Null notificationText means no mention notification at all
	private static void sendMentionNotifications(PlayerList playerList, String notificationText, String style,
	                                             boolean everyone, List<String> mentionedPlayerUuids) {
		if (notificationText == null) {
			return;
		}

		Component notificationComponent = Component.literal(notificationText)
				.withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD);

		if (everyone) {
			// @everyone/@here: notify ALL online players
			for (ServerPlayer player : playerList.getPlayers()) {
				sendMentionNotification(player, notificationComponent, style);
			}
		} else if (mentionedPlayerUuids != null && !mentionedPlayerUuids.isEmpty()) {
			// Direct/role mentions: notify specific players
			for (String uuidStr : mentionedPlayerUuids) {
				try {
					ServerPlayer player = playerList.getPlayer(UUID.fromString(uuidStr));
					if (player != null) {
						sendMentionNotification(player, notificationComponent, style);
					}
				} catch (Exception ignored) {
				}
			}
		}
	}

	private static Component buildNotLinkedMessage(String code) {
		String command = "/link code: " + code;
		return Component.empty()
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.not_linked_1")))
				.append(buildClickable(command, new ClickEvent.CopyToClipboard(command), "linking.tooltip.click_to_copy"))
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.not_linked_2")))
				.append(buildClickable("/dmcc link", new ClickEvent.SuggestCommand("/dmcc link"), "linking.tooltip.click_to_run"))
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.not_linked_3")));
	}

	private static Component buildAlreadyLinkedMessage(String discordName) {
		return Component.empty()
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.already_linked_1", discordName)))
				.append(buildClickable("/dmcc unlink", new ClickEvent.SuggestCommand("/dmcc unlink"), "linking.tooltip.click_to_run"))
				.append(Component.literal(I18nManager.getDmccTranslation("linking.message.already_linked_2")));
	}

	private static Component buildClickable(String text, ClickEvent clickEvent, String tooltipKey) {
		return Component.literal("[" + text + "]").withStyle(style -> style
				.withClickEvent(clickEvent)
				.withHoverEvent(new HoverEvent.ShowText(
						Component.literal(I18nManager.getDmccTranslation(tooltipKey))))
				.withColor(ChatFormatting.GREEN));
	}

	/**
	 * Applies the configured policy to a player who joined without a linked Discord account. Only the
	 * join check is enforced: a player who is already playing is never frozen later on. The kick
	 * policy never reaches this method, it is applied while the player is still logging in.
	 */
	private static void holdUnlinkedPlayer(ServerPlayer player, String code, boolean joinCheck) {
		if (joinCheck && Constants.REQUIRE_LINKING_ENABLED.get() && "freeze".equals(Constants.UNLINKED_PLAYER_ACTION.get())) {
			PlayerFreezeManager.freeze(player);
			player.sendSystemMessage(Component.literal(
					I18nManager.getDmccTranslation("linking.require_linking.frozen")));
		}

		player.sendSystemMessage(buildNotLinkedMessage(code));
	}

	/**
	 * Avatar identifier for webhook URLs: the skin texture hash when the server profile carries one, otherwise
	 * the plain player name (avatar services accept both; an absent texture is unavoidable in offline mode
	 * without a server-side skin provider).
	 */
	private static String playerAvatarIdentifier(ServerPlayer player) {
		String hash = skinTextureHash(player);
		return hash.isEmpty() ? player.getName().getString() : hash;
	}

	private static String playerAvatarIdentifier(CommandSourceStack source) {
		return source.getEntity() instanceof ServerPlayer player ? playerAvatarIdentifier(player) : "";
	}

	private static String skinTextureHash(ServerPlayer player) {
		try {
			var textures = player.getGameProfile().properties().get("textures");
			if (textures == null || textures.isEmpty()) {
				return "";
			}

			String texturesValue = textures.iterator().next().value();
			String cacheKey = player.getStringUUID() + "|" + texturesValue;
			String cached = SKIN_HASH_CACHE.get(cacheKey);
			if (cached != null) {
				return cached;
			}

			String hash = SkinUtils.extractTextureHash(texturesValue);
			if (SKIN_HASH_CACHE.size() >= MAX_SKIN_HASH_CACHE_ENTRIES) {
				SKIN_HASH_CACHE.clear();
			}
			SKIN_HASH_CACHE.put(cacheKey, hash);
			return hash;
		} catch (Exception ignored) {
			return "";
		}
	}

	private static Component buildComponentFromSegments(List<TextSegment> segments) {
		if (segments == null || segments.isEmpty()) {
			return Component.empty();
		}

		MutableComponent root = Component.empty();
		for (TextSegment seg : segments) {
			root.append(buildComponentPart(seg));
		}
		return root;
	}

	private static Component buildComponentFromSegmentsReplacingPlaceholder(List<TextSegment> segments,
	                                                                        String placeholder,
	                                                                        Component replacement) {
		if (segments == null || segments.isEmpty()) {
			return replacement;
		}

		MutableComponent root = Component.empty();
		for (TextSegment segment : segments) {
			if (segment.text == null || segment.text.isEmpty() || !segment.text.contains(placeholder)) {
				root.append(buildComponentPart(segment));
				continue;
			}

			int cursor = 0;
			while (cursor < segment.text.length()) {
				int placeholderStart = segment.text.indexOf(placeholder, cursor);
				if (placeholderStart < 0) {
					String tail = segment.text.substring(cursor);
					if (!tail.isEmpty()) {
						root.append(buildComponentPart(segment.copyWithText(tail)));
					}
					break;
				}

				if (placeholderStart > cursor) {
					String leading = segment.text.substring(cursor, placeholderStart);
					root.append(buildComponentPart(segment.copyWithText(leading)));
				}

				root.append(replacement.copy());
				cursor = placeholderStart + placeholder.length();
			}
		}

		return root;
	}

	private static MutableComponent buildComponentPart(TextSegment segment) {
		MutableComponent part = Component.literal(segment.text == null ? "" : segment.text);
		Style style = Style.EMPTY;

		if (segment.color != null && !segment.color.isEmpty()) {
			TextColor textColor = TextColor.parseColor(segment.color).result().orElse(null);
			if (textColor != null) {
				style = style.withColor(textColor);
			}
		}

		if (segment.bold) {
			style = style.withBold(true);
		}
		if (segment.italic) {
			style = style.withItalic(true);
		}
		if (segment.underlined) {
			style = style.withUnderlined(true);
		}
		if (segment.strikethrough) {
			style = style.withStrikethrough(true);
		}
		if (segment.obfuscated) {
			style = style.withObfuscated(true);
		}

		if (segment.clickUrl != null && !segment.clickUrl.isEmpty()) {
			try {
				style = style.withClickEvent(new ClickEvent.OpenUrl(URI.create(segment.clickUrl)));
			} catch (Exception ignored) {
			}
		}

		if (segment.hoverText != null && !segment.hoverText.isEmpty()) {
			style = style.withHoverEvent(new HoverEvent.ShowText(Component.literal(segment.hoverText)));
		}

		part.withStyle(style);
		return part;
	}

	private static String serializeComponent(Component component) {
		if (component == null || serverInstance == null) {
			return "";
		}
		try {
			return ComponentSerialization.CODEC
					.encodeStart(registryOps(), component)
					.result()
					.map(Object::toString)
					.orElse("");
		} catch (Exception ignored) {
			return "";
		}
	}

	private static Component deserializeComponent(String json) {
		if (json == null || json.isBlank() || serverInstance == null) {
			return null;
		}
		try {
			return ComponentSerialization.CODEC
					.parse(registryOps(), JsonParser.parseString(json))
					.result()
					.orElse(null);
		} catch (Exception ignored) {
			return null;
		}
	}

	// Cached per server: rebuilt only when serverInstance changes
	private static RegistryOps<JsonElement> registryOps() {
		if (opsCache == null || opsServerCache != serverInstance) {
			opsServerCache = serverInstance;
			opsCache = RegistryOps.create(JsonOps.INSTANCE, serverInstance.registryAccess());
		}
		return opsCache;
	}

	private static void sendMentionNotification(ServerPlayer player, Component component, String style) {
		if (style == null) {
			style = DEFAULT_MENTION_STYLE;
		}

		switch (style) {
			case "action_bar" -> player.connection.send(new ClientboundSetActionBarTextPacket(component));
			case "chat" -> player.sendSystemMessage(component);
			default -> {
				// Any unrecognized style falls back to title display
				player.connection.send(new ClientboundSetTitlesAnimationPacket(10, 70, 20));
				player.connection.send(new ClientboundSetTitleTextPacket(component));
				// No subtitle packet is sent: the subtitle was always Component.empty(), and the client
				// renders a null subtitle and an empty subtitle identically while setTitle() still
				// resets the title timer.
			}
		}

		player.connection.send(new ClientboundSoundPacket(
				SoundEvents.NOTE_BLOCK_PLING,
				SoundSource.MASTER,
				player.getX(),
				player.getY(),
				player.getZ(),
				1.0F,
				2.0F,
				player.getRandom().nextLong()
		));
	}
}
