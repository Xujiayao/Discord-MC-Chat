package com.xujiayao.discord_mc_chat.commands;

/**
 * Describes a DMCC command, its arguments and execution entry point.
 *
 * @author Xujiayao
 */
public interface Command {

	String name();

	CommandArgument[] args();

	String description();

	default String usage() {
		StringBuilder usage = new StringBuilder(name());
		for (CommandArgument arg : args()) {
			usage.append(" <").append(arg.name()).append(">");
		}
		return usage.toString();
	}

	/** Sender-specific arguments shown in help. */
	default CommandArgument[] argsForSender(CommandSender sender) {
		return args();
	}

	/** Allows a trailing argument to contain spaces, as in a delegated command. */
	default boolean acceptsExtraArgs() {
		return false;
	}

	/** Controls suggestions for the execute command. Execution checks permissions separately. */
	default boolean isAutoCompletable() {
		return true;
	}

	/** Controls help visibility for this sender. */
	default boolean isVisibleInHelp(CommandSender sender) {
		return true;
	}

	/** Additional help filter for local Minecraft senders. */
	default boolean isVisibleFromMinecraft() {
		return true;
	}

	void execute(CommandSender sender, String... args);

	/**
	 * Describes a single command argument displayed in help and usage text.
	 *
	 * @param name        Argument name shown between angle brackets.
	 * @param description Localized argument description.
	 */
	record CommandArgument(String name, String description) {
	}
}
