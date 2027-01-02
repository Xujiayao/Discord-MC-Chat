package com.xujiayao.discord_mc_chat.commands.impl;

import com.xujiayao.discord_mc_chat.commands.Command;
import com.xujiayao.discord_mc_chat.commands.CommandSender;
import com.xujiayao.discord_mc_chat.config.I18nManager;
import com.xujiayao.discord_mc_chat.events.CoreEvents;
import com.xujiayao.discord_mc_chat.events.EventManager;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Delegates authorized whitelist additions to Minecraft for name and UUID resolution.
 *
 * @author Xujiayao
 */
public final class WhitelistCommand implements Command {

	private static final int WHITELIST_COMMAND_TIMEOUT_SECONDS = 10;

	@Override
	public String name() {
		return "whitelist";
	}

	@Override
	public CommandArgument[] args() {
		return new CommandArgument[]{
				new CommandArgument("player", I18nManager.getDmccTranslation("commands.whitelist.args_desc.player"))
		};
	}

	@Override
	public String description() {
		return I18nManager.getDmccTranslation("commands.whitelist.description");
	}

	@Override
	public boolean isVisibleFromMinecraft() {
		return false;
	}

	@Override
	public void execute(CommandSender sender, String... args) {
		String player = args[0];

		// CommandManager checks permissions.command_levels.whitelist before this privileged dispatch.
		CommandSender elevatedSender = new CommandSender() {
			@Override
			public void reply(String message) {
				sender.reply(message);
			}

			@Override
			public void replyWithFile(String message, byte[] fileData, String fileName) {
				sender.replyWithFile(message, fileData, fileName);
			}

			@Override
			public int getOpLevel() {
				return 4; // Max permission to bypass native /whitelist OP 3 restriction
			}
		};

		CompletableFuture<Void> completionFuture = new CompletableFuture<>();

		EventManager.post(new CoreEvents.MinecraftCommandExecutionEvent(elevatedSender, "whitelist add " + player, completionFuture));

		// Remote execution collects the reply buffer when this method returns.
		try {
			completionFuture.get(WHITELIST_COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
		} catch (Exception ignored) {
			// Timeout or interruption - output produced so far will still be in the sender's buffer.
		}
	}
}
