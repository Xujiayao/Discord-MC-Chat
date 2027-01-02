package com.xujiayao.discord_mc_chat.minecraft.commands;

import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.events.CoreEvents.MinecraftCommandAutoCompleteEvent;
import com.xujiayao.discord_mc_chat.events.CoreEvents.MinecraftCommandExecutionEvent;
import com.xujiayao.discord_mc_chat.events.EventManager;
import com.xujiayao.discord_mc_chat.utils.ExecutorServiceUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Executes remote commands on the game thread and delivers console output on a worker.
 *
 * @author Xujiayao
 */
public final class ConsoleCommands implements AutoCloseable {
	private final MinecraftServer server;
	private final Set<CompletableFuture<Void>> pending = ConcurrentHashMap.newKeySet();
	private final ScheduledExecutorService replies = Executors.newSingleThreadScheduledExecutor(
			ExecutorServiceUtils.newThreadFactory("DMCC-ConsoleReplies"));

	public ConsoleCommands(MinecraftServer server) {
		this.server = server;
	}

	public static void register(Supplier<ConsoleCommands> current) {
		EventManager.register(MinecraftCommandExecutionEvent.class, event -> {
			var commands = current.get();
			if (commands == null) {
				reply(event, I18nManager.getDmccTranslation("commands.console.server_not_ready"));
				return;
			}
			commands.submit(event);
		});
		EventManager.register(MinecraftCommandAutoCompleteEvent.class, event -> {
			var commands = current.get();
			if (commands == null) return;
			String input = event.input() == null ? "" : event.input();
			event.suggestions().addAll(ConsoleSuggestions.suggest(commands.server, input, Math.max(0, event.opLevel())));
		});
	}

	static CommandSourceStack source(MinecraftServer server, DmccRconConsoleSource output, int level) {
		return new CommandSourceStack(output, Vec3.atLowerCornerOf(server.getRespawnData().pos()), Vec2.ZERO,
				server.findRespawnDimension(), LevelBasedPermissionSet.forLevel(PermissionLevel.byId(level)),
				Component.literal("DMCC"), server);
	}

	private void submit(MinecraftCommandExecutionEvent event) {
		var done = event.completionFuture();
		pending.add(done);
		done.whenComplete((_, _) -> pending.remove(done));
		if (replies.isShutdown()) done.cancel(false);
		else server.execute(() -> execute(event));
	}

	private void execute(MinecraftCommandExecutionEvent event) {
		if (event.completionFuture().isDone() || replies.isShutdown()) return;
		try {
			var output = new DmccRconConsoleSource(server);
			var source = source(server, output, Math.max(0, event.sender().getOpLevel()));
			server.getCommands().performPrefixedCommand(source, event.commandLine());
			String result = output.getCommandResponse();
			if (result.isEmpty()) poll(output, event, 49);
			else replies.execute(() -> reply(event, result));
		} catch (RuntimeException e) {
			event.completionFuture().completeExceptionally(e);
		}
	}

	// Allow another 100 ms after the first delayed line to collect trailing output.
	private void poll(DmccRconConsoleSource output, MinecraftCommandExecutionEvent event, int remaining) {
		boolean collect = remaining <= 0 || !output.getCommandResponse().isEmpty();
		replies.schedule(() -> {
			if (event.completionFuture().isDone()) return;
			if (collect) reply(event, output.getCommandResponse());
			else poll(output, event, remaining - 1);
		}, 100, TimeUnit.MILLISECONDS);
	}

	private static void reply(MinecraftCommandExecutionEvent event, String message) {
		try {
			event.sender().reply(message);
			event.completionFuture().complete(null);
		} catch (RuntimeException e) {
			event.completionFuture().completeExceptionally(e);
		}
	}

	@Override public void close() {
		replies.shutdownNow();
		pending.forEach(done -> done.cancel(false));
	}
}
