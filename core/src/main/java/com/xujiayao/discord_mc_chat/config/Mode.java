package com.xujiayao.discord_mc_chat.config;

/**
 * Identifies the running process and its configuration key.
 *
 * @author Xujiayao
 */
public enum Mode {
	UNSET(""),
	SINGLE_SERVER("single_server"),
	MULTI_SERVER_CLIENT("multi_server_client"),
	STANDALONE("standalone");

	private final String key;

	Mode(String key) {
		this.key = key;
	}

	static Mode gameMode(String key) {
		if (SINGLE_SERVER.key.equals(key)) return SINGLE_SERVER;
		if (MULTI_SERVER_CLIENT.key.equals(key)) return MULTI_SERVER_CLIENT;
		return UNSET;
	}

	public boolean isHub() {
		return this == SINGLE_SERVER || this == STANDALONE;
	}

	public String templateKey() {
		return this == STANDALONE ? STANDALONE.key : SINGLE_SERVER.key;
	}

	@Override
	public String toString() {
		return key;
	}
}
