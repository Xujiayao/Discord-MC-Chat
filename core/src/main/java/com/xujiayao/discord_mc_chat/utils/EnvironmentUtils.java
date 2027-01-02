package com.xujiayao.discord_mc_chat.utils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Detects the Minecraft runtime and reads game and DMCC version metadata.
 *
 * @author Xujiayao
 */
public final class EnvironmentUtils {

	// Cache the classpath probe and version lookup, including failures.
	private static volatile Boolean minecraftEnvironment;

	private static volatile String minecraftVersion;
	private static volatile Throwable minecraftVersionFailure;

	private EnvironmentUtils() {
	}

	public static boolean isMinecraftEnvironment() {
		Boolean cached = minecraftEnvironment;
		if (cached != null) {
			return cached;
		}

		boolean result = false;
		try {
			Class.forName("net.minecraft.SharedConstants");
			result = true;
		} catch (ClassNotFoundException ignored) {
		}

		minecraftEnvironment = result;
		return result;
	}

	/**
	 * Should only be called if running in a Minecraft environment.
	 */
	public static String getMinecraftVersion() {
		Throwable failure = minecraftVersionFailure;
		if (failure != null) {
			throw new RuntimeException("Failed to get Minecraft version", failure);
		}

		String cached = minecraftVersion;
		if (cached != null) {
			return cached;
		}

		try {
			Class<?> sharedConstantsClass = Class.forName("net.minecraft.SharedConstants");
			Object worldVersionObject = sharedConstantsClass.getMethod("getCurrentVersion").invoke(null);
			String version = (String) worldVersionObject.getClass().getMethod("name").invoke(worldVersionObject);
			minecraftVersion = version;
			return version;
		} catch (Exception e) {
			minecraftVersionFailure = e;
			throw new RuntimeException("Failed to get Minecraft version", e);
		}
	}

	public static String getDmccVersion() {
		String filePath = "/dmcc_version.txt";

		try (InputStream versionStream = EnvironmentUtils.class.getResourceAsStream(filePath)) {
			if (versionStream == null) {
				throw new RuntimeException("File \"" + filePath + "\" not found");
			}

			String version = new String(versionStream.readAllBytes(), StandardCharsets.UTF_8).trim();

			if (version.isBlank()) {
				throw new RuntimeException("Version field not found in \"" + filePath + "\"");
			}

			return version;
		} catch (IOException e) {
			throw new RuntimeException("Failed to identify DMCC version", e);
		}
	}
}
