package com.xujiayao.discord_mc_chat.commands;

/**
 * Supplies the caller's permissions and receives command replies.
 *
 * @author Xujiayao
 */
public interface CommandSender {

	void reply(String message);

	/** Senders without attachment support return the text alone. */
	default void replyWithFile(String message, byte[] fileData, String fileName) {
		reply(message);
	}

	/** Defaults to OP 4 for the local terminal. Remote senders must supply their resolved level. */
	default int getOpLevel() {
		return 4;
	}
}
