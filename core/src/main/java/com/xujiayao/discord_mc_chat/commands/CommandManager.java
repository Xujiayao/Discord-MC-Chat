package com.xujiayao.discord_mc_chat.commands;

import com.xujiayao.discord_mc_chat.commands.impl.ConsoleCommand;
import com.xujiayao.discord_mc_chat.commands.impl.ExecuteCommand;
import com.xujiayao.discord_mc_chat.commands.impl.HelpCommand;
import com.xujiayao.discord_mc_chat.commands.impl.InfoCommand;
import com.xujiayao.discord_mc_chat.commands.impl.LinkCommand;
import com.xujiayao.discord_mc_chat.commands.impl.LinksCommand;
import com.xujiayao.discord_mc_chat.commands.impl.LogCommand;
import com.xujiayao.discord_mc_chat.commands.impl.ReloadCommand;
import com.xujiayao.discord_mc_chat.commands.impl.ShutdownCommand;
import com.xujiayao.discord_mc_chat.commands.impl.StatsCommand;
import com.xujiayao.discord_mc_chat.commands.impl.UnlinkCommand;
import com.xujiayao.discord_mc_chat.commands.impl.UpdateCommand;
import com.xujiayao.discord_mc_chat.commands.impl.WhitelistCommand;
import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.config.Mode;
import com.xujiayao.discord_mc_chat.config.ModeManager;
import com.xujiayao.discord_mc_chat.network.NetworkManager;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Registers commands for the active mode and dispatches authorized requests.
 *
 * @author Xujiayao
 */
public final class CommandManager {

	private static volatile Map<String, Command> commands = Map.of();
	private static ExecutorService commandExecutor;

	private CommandManager() {
	}

	public static synchronized void initialize(boolean ready) {
		if (commandExecutor == null) {
			commandExecutor = Executors.newSingleThreadExecutor(ExecutorServiceUtils.newThreadFactory("DMCC-Command"));
		}
		var registry = new LinkedHashMap<String, Command>();
		register(registry, new HelpCommand(), new ReloadCommand());
		if (ModeManager.getMode() == Mode.STANDALONE) register(registry, new ShutdownCommand());
		if (ready) {
			register(registry, new InfoCommand(), new LogCommand(), new UpdateCommand(), new LinkCommand(), new UnlinkCommand());
			switch (ModeManager.getMode()) {
				case STANDALONE -> register(registry, new ConsoleCommand(), new ExecuteCommand(), new LinksCommand());
				case SINGLE_SERVER -> register(registry, new ConsoleCommand(), new LinksCommand(), new StatsCommand(), new WhitelistCommand());
				case MULTI_SERVER_CLIENT -> register(registry, new StatsCommand(), new WhitelistCommand());
			}
		}
		commands = Map.copyOf(registry);
	}

	private static void register(Map<String, Command> registry, Command... entries) {
		for (Command command : entries) registry.put(command.name(), command);
	}

	/** Reload runs on the command thread. Invalidate queued work and keep the single worker. */
	public static synchronized void pause() {
		commands = Map.of();
	}

	public static synchronized void shutdown() {
		pause();
		if (commandExecutor != null) {
			commandExecutor.shutdown();
			commandExecutor = null;
		}
	}

	public static Collection<Command> getCommands() {
		return commands.values();
	}

	public static void execute(CommandSender sender, String name, String... args) {
		executeAndWait(sender, name, args);
	}

	/** Completes after execution, or exceptionally if a reload superseded this request. */
	public static synchronized CompletableFuture<Void> executeAndWait(CommandSender sender, String name, String... args) {
		var registry = commands;
		if (registry.isEmpty()) {
			return CompletableFuture.failedFuture(new RejectedExecutionException("Command dispatcher is paused"));
		}
		return CompletableFuture.runAsync(() -> {
			if (registry != commands) throw new RejectedExecutionException("Command expired during reload");
			executeInternal(registry.get(name), sender, name, args);
		}, commandExecutor);
	}

	private static void executeInternal(Command command, CommandSender sender, String name, String... args) {
		if (command == null) {
			sender.reply(I18nManager.getDmccTranslation("terminal.unknown_command", name));
			return;
		}

		// Edge authorization: compare sender's OP level against local config requirement
		int requiredOp = ConfigManager.getInt("permissions.command_levels." + name, 4);
		if (sender.getOpLevel() < requiredOp) {
			sender.reply(I18nManager.getDmccTranslation("commands.insufficient_permission"));
			return;
		}

		int expectedArgs = command.args().length;

		if (args.length < expectedArgs || (args.length > expectedArgs && !command.acceptsExtraArgs())) {
			sender.reply(I18nManager.getDmccTranslation("commands.invalid_usage", command.usage()));
			return;
		}

		try {
			command.execute(sender, args);
		} catch (Exception e) {
			sender.reply(I18nManager.getDmccTranslation("commands.execution_failed", e.getMessage()));
		}
	}

	/**
	 * Resolves a multi-server target specification into the client names to act on.
	 *
	 * @param sender     The sender to report resolution failures to.
	 * @param target     Either {@code all_online_clients} or the name of a configured client.
	 * @param i18nPrefix Translation prefix of the calling command ({@code commands.console} or {@code commands.execute}).
	 * @return The resolved target, or {@code null} when the target is invalid and the sender was already notified.
	 */
	public static ResolvedTarget resolveTarget(CommandSender sender, String target, String i18nPrefix) {
		List<String> allConnected = NetworkManager.getConnectedClientNames();

		if ("all_online_clients".equalsIgnoreCase(target)) {
			if (allConnected.isEmpty()) {
				sender.reply(I18nManager.getDmccTranslation(i18nPrefix + ".no_online_clients"));
				return null;
			}
			return new ResolvedTarget(allConnected, I18nManager.getDmccTranslation(i18nPrefix + ".all_online_clients"));
		}

		if (ConfigManager.servers().find(target) == null) {
			sender.reply(I18nManager.getDmccTranslation(i18nPrefix + ".invalid_target", target, allConnected));
			return null;
		}

		if (!allConnected.contains(target)) {
			sender.reply(I18nManager.getDmccTranslation(i18nPrefix + ".client_offline", target));
			return null;
		}

		return new ResolvedTarget(List.of(target), target);
	}

	/**
	 * A resolved multi-server target: the client names to act on and the display name reported to the sender.
	 *
	 * @param clientNames Connected client names to send the request to.
	 * @param displayName Name shown to the sender in user-facing messages.
	 */
	public record ResolvedTarget(List<String> clientNames, String displayName) {
	}
}
