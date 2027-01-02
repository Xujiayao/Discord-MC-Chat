package com.xujiayao.discord_mc_chat.server.linking;

import com.xujiayao.discord_mc_chat.config.I18nManager;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static com.xujiayao.discord_mc_chat.Constants.LOGGER;

/**
 * Issues single-use linking codes and refreshes their five-minute lifetime.
 *
 * @author Xujiayao
 */
public final class VerificationCodeManager {

	private static final int CODE_LENGTH = 6;
	private static final long CODE_EXPIRY_MILLIS = 5 * 60 * 1000L;
	private static final char[] CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray(); // Exclude I/O/0/1 for readability.
	private static final SecureRandom RANDOM = new SecureRandom();

	// Update the code and UUID indexes atomically, including expiry and consumption.
	private static final Object LOCK = new Object();
	private static final Map<String, PendingVerification> PENDING_CODES = new HashMap<>();
	private static final Map<String, String> UUID_TO_CODE = new HashMap<>();

	private VerificationCodeManager() {
	}

	public static String generateOrRefreshCode(String minecraftUuid, String playerName) {
		String code;
		boolean refresh;
		synchronized (LOCK) {
			long now = System.currentTimeMillis();
			purgeExpired(now);
			code = UUID_TO_CODE.get(minecraftUuid);
			refresh = code != null;
			if (!refresh) {
				do {
					code = generateCode();
				} while (PENDING_CODES.containsKey(code));
				UUID_TO_CODE.put(minecraftUuid, code);
			}
			PENDING_CODES.put(code, new PendingVerification(minecraftUuid, playerName, now + CODE_EXPIRY_MILLIS));
		}
		LOGGER.info(I18nManager.getDmccTranslation(refresh ? "linking.verification.refreshed" : "linking.verification.generated", playerName));
		return code;
	}

	/** Returns null for an invalid, expired or previously consumed code. */
	public static PendingVerification consumeCode(String code) {
		PendingVerification pending;
		synchronized (LOCK) {
			purgeExpired(System.currentTimeMillis());
			pending = PENDING_CODES.remove(code.toUpperCase(Locale.ROOT));
			if (pending == null) return null;
			UUID_TO_CODE.remove(pending.minecraftUuid());
		}
		LOGGER.info(I18nManager.getDmccTranslation("linking.verification.consumed", pending.playerName()));
		return pending;
	}

	public static void clear() {
		synchronized (LOCK) {
			PENDING_CODES.clear();
			UUID_TO_CODE.clear();
		}
	}

	private static void purgeExpired(long now) {
		PENDING_CODES.values().removeIf(entry -> {
			if (entry.expiresAt() > now) return false;
			UUID_TO_CODE.remove(entry.minecraftUuid());
			return true;
		});
	}

	private static String generateCode() {
		StringBuilder sb = new StringBuilder(CODE_LENGTH);
		for (int i = 0; i < CODE_LENGTH; i++) {
			sb.append(CODE_CHARS[RANDOM.nextInt(CODE_CHARS.length)]);
		}
		return sb.toString();
	}

	/** A requested link and its expiration time in epoch milliseconds. */
	public record PendingVerification(String minecraftUuid, String playerName, long expiresAt) {
	}
}
