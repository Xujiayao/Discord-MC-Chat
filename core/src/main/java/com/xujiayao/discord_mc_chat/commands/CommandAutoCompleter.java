package com.xujiayao.discord_mc_chat.commands;

import com.xujiayao.discord_mc_chat.commands.impl.StatsCommand;
import com.xujiayao.discord_mc_chat.config.ConfigManager;
import com.xujiayao.discord_mc_chat.utils.LogFileUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Provides auto-complete suggestions for DMCC commands.
 * Used on the client side to generate suggestions in response to server requests.
 * <p>
 * Suggestions are filtered based on the sender's OP level to ensure
 * users only see commands they are authorized to execute.
 *
 * @author Xujiayao
 */
public final class CommandAutoCompleter {

	private CommandAutoCompleter() {
	}

	/** Accepts the entire input, including trailing spaces that start a new argument. */
	public static List<String> getSuggestions(String input, int opLevel) {
		List<String> suggestions = new ArrayList<>();

		if (input == null || input.isBlank()) {
			CommandManager.getCommands().stream()
					.sorted(Comparator.comparing(Command::name))
					.forEach(cmd -> addCommandIfAuthorized(cmd, opLevel, suggestions));

			return suggestions;
		}

		String trimmed = input.trim();
		String[] parts = trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
		boolean hasTrailingSpace = input.endsWith(" ");

		if (parts.length == 0) {
			return suggestions;
		}

		String commandName = parts[0].toLowerCase();

		if (parts.length == 1 && !hasTrailingSpace) {
			// Offer arguments even before the first space after an exact command name.
			switch (commandName) {
				case "stats" -> {
					return suggestStats(parts, false, opLevel);
				}
				case "log" -> {
					return suggestLog(parts, opLevel);
				}
				case "whitelist" -> {
					return suggestWhitelist(parts, false, opLevel);
				}
			}

			CommandManager.getCommands().stream()
					.filter(cmd -> cmd.name().startsWith(commandName))
					.filter(Command::isAutoCompletable)
					.sorted(Comparator.comparing(Command::name))
					.forEach(cmd -> addCommandIfAuthorized(cmd, opLevel, suggestions));

			return suggestions;
		}

		return switch (commandName) {
			case "stats" -> suggestStats(parts, hasTrailingSpace, opLevel);
			case "log" -> suggestLog(parts, opLevel);
			case "whitelist" -> suggestWhitelist(parts, hasTrailingSpace, opLevel);
			default -> {
				Command command = null;
				for (Command cmd : CommandManager.getCommands()) {
					if (cmd.name().equals(commandName)) {
						command = cmd;
						break;
					}
				}
				if (command != null && command.args().length == 0) {
					addCommandIfAuthorized(command, opLevel, suggestions);
				}
				yield suggestions;
			}
		};
	}

	private static List<String> suggestLog(String[] parts, int opLevel) {
		List<String> suggestions = new ArrayList<>();
		if (opLevel < ConfigManager.getInt("permissions.command_levels.log", 4)) {
			return suggestions;
		}

		List<String> logFiles = LogFileUtils.listLogFiles();

		if (parts.length == 1) {
			for (String file : logFiles) {
				suggestions.add("log " + file);
			}
			return suggestions;
		}

		if (parts.length == 2) {
			String fileInput = parts[1];
			String lowerInput = fileInput.toLowerCase();

			List<String> exact = new ArrayList<>();
			List<String> prefix = new ArrayList<>();
			List<String> contains = new ArrayList<>();

			for (String file : logFiles) {
				String lower = file.toLowerCase();
				if (lower.equals(lowerInput)) {
					exact.add(file);
				} else if (lower.startsWith(lowerInput)) {
					prefix.add(file);
				} else if (lower.contains(lowerInput)) {
					contains.add(file);
				}
			}

			// Keep an exact match selectable after the longer and partial matches.
			for (String file : prefix) {
				suggestions.add("log " + file);
			}
			for (String file : contains) {
				suggestions.add("log " + file);
			}
			for (String file : exact) {
				suggestions.add("log " + file);
			}
			return suggestions;
		}

		return suggestions;
	}

	private static List<String> suggestStats(String[] parts, boolean hasTrailingSpace, int opLevel) {
		List<String> suggestions = new ArrayList<>();
		if (opLevel < ConfigManager.getInt("permissions.command_levels.stats", 4)) {
			return suggestions;
		}

		StatsCommand.StatsProvider provider = StatsCommand.getProvider();
		if (provider == null) {
			return suggestions;
		}

		if (parts.length == 1) {
			for (String type : provider.getStatTypes()) {
				suggestions.add("stats " + type + " <stat>");
			}
			return suggestions;
		}

		if (parts.length == 2 && !hasTrailingSpace) {
			String typeInput = normalizeMinecraftNamespace(parts[1]);
			String lowerType = typeInput.toLowerCase();

			List<String> exactType = new ArrayList<>();
			List<String> prefixType = new ArrayList<>();
			List<String> containsType = new ArrayList<>();

			for (String type : provider.getStatTypes()) {
				String lower = type.toLowerCase();
				if (lower.equals(lowerType)) {
					exactType.add(type);
				} else if (lower.startsWith(lowerType)) {
					prefixType.add(type);
				} else if (lower.contains(lowerType)) {
					containsType.add(type);
				}
			}

			for (String type : prefixType) {
				suggestions.add("stats " + type + " <stat>");
			}
			for (String type : containsType) {
				suggestions.add("stats " + type + " <stat>");
			}

			// An exact type starts stat suggestions even before the next space.
			if (!exactType.isEmpty()) {
				String type = exactType.getFirst();
				for (String stat : provider.getStatNames(type)) {
					suggestions.add("stats " + type + " " + stat);
				}
			}

			return suggestions;
		}

		if (parts.length == 2) {
			String type = normalizeMinecraftNamespace(parts[1]);
			for (String stat : provider.getStatNames(type)) {
				suggestions.add("stats " + type + " " + stat);
			}
			return suggestions;
		}

		if (parts.length == 3 && !hasTrailingSpace) {
			String type = normalizeMinecraftNamespace(parts[1]);
			String statInput = normalizeMinecraftNamespace(parts[2]);
			String lowerStat = statInput.toLowerCase();

			List<String> exactStat = new ArrayList<>();
			List<String> prefixStat = new ArrayList<>();
			List<String> containsStat = new ArrayList<>();

			for (String stat : provider.getStatNames(type)) {
				String lower = stat.toLowerCase();
				if (lower.equals(lowerStat)) {
					exactStat.add(stat);
				} else if (lower.startsWith(lowerStat)) {
					prefixStat.add(stat);
				} else if (lower.contains(lowerStat)) {
					containsStat.add(stat);
				}
			}

			for (String stat : prefixStat) {
				suggestions.add("stats " + type + " " + stat);
			}
			for (String stat : containsStat) {
				suggestions.add("stats " + type + " " + stat);
			}
			for (String stat : exactStat) {
				suggestions.add("stats " + type + " " + stat);
			}

			return suggestions;
		}

		return suggestions;
	}

	private static String normalizeMinecraftNamespace(String value) {
		return StatsCommand.normalizeMinecraftNamespace(value);
	}

	private static List<String> suggestWhitelist(String[] parts, boolean hasTrailingSpace, int opLevel) {
		List<String> suggestions = new ArrayList<>();
		if (opLevel < ConfigManager.getInt("permissions.command_levels.whitelist", 4)) {
			return suggestions;
		}

		if (parts.length == 1) {
			suggestions.add("whitelist <player>");
			return suggestions;
		}

		if (parts.length == 2) {
			if (hasTrailingSpace) {
				return suggestions;
			}
			suggestions.add("whitelist " + parts[1]);
			return suggestions;
		}

		return suggestions;
	}

	private static void addCommandIfAuthorized(Command cmd, int opLevel, List<String> suggestions) {
		if (!cmd.isAutoCompletable()) {
			return;
		}
		int requiredOp = ConfigManager.getInt("permissions.command_levels." + cmd.name(), 4);
		if (opLevel >= requiredOp) {
			suggestions.add(cmd.usage());
		}
	}
}
