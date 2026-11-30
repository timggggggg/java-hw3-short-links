package ru.mephi.shortlinks.infra;

import ru.mephi.shortlinks.core.LinkException;
import ru.mephi.shortlinks.core.LinkPolicy;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Properties;
import java.util.Set;

public record AppConfig(LinkPolicy policy, Path dataFile, Duration cleanupInterval) {
    private static final Set<String> KEYS = Set.of("short.base", "link.ttl", "link.defaultLimit",
            "link.maxLimit", "cleanup.interval", "data.file");

    public static AppConfig load(Path path) throws IOException {
        Path configFile = path.toAbsolutePath().normalize();
        try {
            Properties properties = readConfig(configFile);
            for (String key : properties.stringPropertyNames()) {
                if (!KEYS.contains(key)) {
                    throw new IllegalArgumentException("Неизвестный параметр " + key);
                }
            }

            String base = value(properties, "short.base", "https://short.local/");
            Duration ttl = duration(properties, "link.ttl", "PT24H");
            try {
                Instant.now().plus(ttl);
            } catch (ArithmeticException | DateTimeException exception) {
                throw new IllegalArgumentException("link.ttl слишком велик", exception);
            }
            int defaultLimit = positiveInt(properties, "link.defaultLimit", "10");
            int maxLimit = positiveInt(properties, "link.maxLimit", "10000");
            if (defaultLimit > maxLimit) {
                throw new IllegalArgumentException("link.defaultLimit превышает link.maxLimit");
            }
            LinkPolicy policy = new LinkPolicy(base, ttl, defaultLimit, maxLimit);

            String dataPath = value(properties, "data.file", ".short-links/links.properties");
            Path dataFile = configFile.resolveSibling(dataPath).normalize();
            Duration cleanupInterval = duration(properties, "cleanup.interval", "PT1S");
            try {
                if (cleanupInterval.toMillis() < 1) {
                    throw new IllegalArgumentException("cleanup.interval должен быть не меньше 1 мс");
                }
            } catch (ArithmeticException exception) {
                throw new IllegalArgumentException("cleanup.interval слишком велик", exception);
            }
            return new AppConfig(policy, dataFile, cleanupInterval);
        } catch (IllegalArgumentException | LinkException exception) {
            throw new IOException("Неверные настройки в файле " + configFile + ". "
                    + exception.getMessage(), exception);
        } catch (IOException exception) {
            throw new IOException("Не удалось прочитать файл настроек " + configFile + ". "
                    + exception.getMessage(), exception);
        }
    }

    private static Properties readConfig(Path path) throws IOException {
        try {
            return StrictProperties.read(path);
        } catch (NoSuchFileException exception) {
            return new Properties();
        }
    }

    private static String value(Properties properties, String key, String fallback) {
        String value = properties.getProperty(key, fallback).strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Параметр " + key + " пуст");
        }
        return value;
    }

    private static int positiveInt(Properties properties, String key, String fallback) {
        try {
            int result = Integer.parseInt(value(properties, key, fallback));
            if (result > 0) {
                return result;
            }
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Параметр " + key + " должен быть положительным целым числом",
                    exception);
        }
        throw new IllegalArgumentException("Параметр " + key + " должен быть положительным целым числом");
    }

    private static Duration duration(Properties properties, String key, String fallback) {
        Duration result;
        try {
            result = Duration.parse(value(properties, key, fallback));
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("Параметр " + key + " должен задавать интервал ISO-8601", exception);
        }
        if (result.isZero() || result.isNegative()) {
            throw new IllegalArgumentException("Параметр " + key + " должен задавать положительный интервал");
        }
        return result;
    }
}
