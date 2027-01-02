package com.xujiayao.discord_mc_chat.logging.impl;

import com.xujiayao.discord_mc_chat.utils.EnvironmentUtils;
import com.xujiayao.discord_mc_chat.utils.StringUtils;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.LegacyAbstractLogger;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * DMCC Logger implementation.
 * <p>
 * Only the level checks, the caller name and the normalized logging call are implemented here; every
 * {@code trace}/{@code debug}/{@code info}/{@code warn}/{@code error} overload (including the {@link Marker}
 * variants) is provided by {@link LegacyAbstractLogger}.
 *
 * @author Xujiayao
 */
public final class LoggerImpl extends LegacyAbstractLogger {

	private static volatile PrintWriter fileWriter;
	private static volatile boolean fileWriterInitialized = false;
	private static volatile boolean consoleAnsiEnabled = true;

	// The standalone console forwarder replays this process's log from its beginning.
	private static volatile Path currentLogFilePath;

	private static final DateTimeFormatter LOG_TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

	private static final boolean IS_MINECRAFT_ENV = EnvironmentUtils.isMinecraftEnvironment();

	private final Object minecraftLogger;

	private final Map<String, Method> logMethods = new HashMap<>();
	private final Map<String, Method> logThrowMethods = new HashMap<>();

	public LoggerImpl(String name) {
		this.name = name;

		if (IS_MINECRAFT_ENV) {
			try {
				String loggerClassName = "dmcc_dep.org.slf4j.Logger";
				String loggerFactoryClassName = "dmcc_dep.org.slf4j.LoggerFactory";

				Class<?> loggerClass = Class.forName(loggerClassName.replace("dmcc_dep.", ""));

				Class<?> loggerFactoryClass = Class.forName(loggerFactoryClassName.replace("dmcc_dep.", ""));
				this.minecraftLogger = loggerFactoryClass.getMethod("getLogger", String.class).invoke(null, "discord_mc_chat");

				logMethods.put("TRACE", loggerClass.getMethod("trace", String.class));
				logMethods.put("DEBUG", loggerClass.getMethod("debug", String.class));
				logMethods.put("INFO", loggerClass.getMethod("info", String.class));
				logMethods.put("WARN", loggerClass.getMethod("warn", String.class));
				logMethods.put("ERROR", loggerClass.getMethod("error", String.class));

				logThrowMethods.put("TRACE", loggerClass.getMethod("trace", String.class, Throwable.class));
				logThrowMethods.put("DEBUG", loggerClass.getMethod("debug", String.class, Throwable.class));
				logThrowMethods.put("INFO", loggerClass.getMethod("info", String.class, Throwable.class));
				logThrowMethods.put("WARN", loggerClass.getMethod("warn", String.class, Throwable.class));
				logThrowMethods.put("ERROR", loggerClass.getMethod("error", String.class, Throwable.class));
			} catch (ClassNotFoundException | InvocationTargetException | IllegalAccessException |
			         NoSuchMethodException e) {
				throw new RuntimeException("Failed to initialize DMCC Logger", e);
			}
		} else {
			minecraftLogger = null;
			initializeFileWriter();
		}
	}

	private static void initializeFileWriter() {
		synchronized (LoggerImpl.class) {
			if (!fileWriterInitialized) {
				try {
					Files.createDirectories(Paths.get("logs"));
					String fileName = "logs/DMCC_" + new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date()) + ".log";
					Path logFilePath = Paths.get(fileName);
					fileWriter = new PrintWriter(Files.newBufferedWriter(logFilePath, StandardCharsets.UTF_8,
							StandardOpenOption.CREATE, StandardOpenOption.APPEND), true);
					currentLogFilePath = logFilePath;
				} catch (IOException e) {
					System.err.println("Failed to create log file: " + e.getMessage());
					e.printStackTrace(System.err);
				} finally {
					fileWriterInitialized = true;
				}
			}
		}
	}

	/** Release the writer so a later standalone log call can reopen it. */
	public static void shutdown() {
		synchronized (LoggerImpl.class) {
			if (fileWriter != null) {
				fileWriter.close();
				fileWriter = null;
			}
			fileWriterInitialized = false;
		}
	}

	public static void setConsoleAnsiEnabled(boolean enabled) {
		consoleAnsiEnabled = enabled;
	}

	/** The last log opened successfully in this JVM, or null before initialization. */
	public static Path getCurrentLogFilePath() {
		return currentLogFilePath;
	}

	@Override
	public boolean isTraceEnabled() {
		return false;
	}

	@Override
	public boolean isDebugEnabled() {
		return false;
	}

	@Override
	public boolean isInfoEnabled() {
		return true;
	}

	@Override
	public boolean isWarnEnabled() {
		return true;
	}

	@Override
	public boolean isErrorEnabled() {
		return true;
	}

	@Override
	protected String getFullyQualifiedCallerName() {
		return name;
	}

	@Override
	protected void handleNormalizedLoggingCall(Level level, Marker marker, String message, Object[] arguments, Throwable throwable) {
		log(level.name(), StringUtils.format(message, arguments), throwable);
	}

	private void log(String level, String msg, Throwable t) {
		// Keep embedded newlines in a message on one physical line.
		msg = StringUtils.escape(msg);

		if (IS_MINECRAFT_ENV) {
			try {
				if (t == null) {
					Method m = logMethods.get(level);
					m.invoke(minecraftLogger, msg);
				} else {
					Method m = logThrowMethods.get(level);
					m.invoke(minecraftLogger, msg, t);
				}
			} catch (InvocationTargetException | IllegalAccessException e) {
				throw new RuntimeException("Failed to log message: " + msg, e);
			}
		} else {
			String time = LocalTime.now().format(LOG_TIME_FORMATTER);
			String thread = Thread.currentThread().getName();

			if (!fileWriterInitialized) {
				initializeFileWriter();
			}

			if (fileWriter != null) {
				fileWriter.println(StringUtils.format("[{}] [{}/{}]: {}", time, thread, level, msg));
				if (t != null) {
					t.printStackTrace(fileWriter);
				}
			}

			String consoleLine;
			if (consoleAnsiEnabled) {
				String color = switch (level) {
					case "INFO" -> "\u001B[32m";
					case "WARN" -> "\u001B[33m";
					case "ERROR" -> "\u001B[31m";
					default -> "\u001B[0m";
				};
				consoleLine = StringUtils.format("[{}] [{}/{}{}\u001B[0m]: {}", time, thread, color, level, msg);
			} else {
				consoleLine = StringUtils.format("[{}] [{}/{}]: {}", time, thread, level, msg);
			}

			System.out.println(consoleLine);

			if (t != null) {
				t.printStackTrace(System.out);
			}
		}
	}
}
