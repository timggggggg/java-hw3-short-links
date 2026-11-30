package ru.mephi.shortlinks.cli;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import ru.mephi.shortlinks.core.LinkService;
import ru.mephi.shortlinks.infra.AppConfig;
import ru.mephi.shortlinks.infra.FileLinkStore;

public final class Main {
    private Main() {
    }

    public static void main(String[] arguments) {
        Console terminal = System.console();
        PrintWriter errors = terminal == null
                ? new PrintWriter(System.err, true, StandardCharsets.UTF_8) : terminal.writer();
        int status = launch(arguments, terminal, errors);
        if (status != 0) {
            System.exit(status);
        }
    }

    private static int launch(String[] arguments, Console terminal, PrintWriter errors) {
        if (arguments.length > 1) {
            errors.println("Используйте java -jar target/short-links.jar [путь-к-конфигурации]");
            return 2;
        }
        try {
            Path configPath = Path.of(arguments.length == 0 ? "app.properties" : arguments[0]);
            AppConfig config = AppConfig.load(configPath);
            try (FileLinkStore store = new FileLinkStore(config.dataFile())) {
                LinkService service = new LinkService(store, Clock.systemUTC(), config.policy());
                BufferedReader input = new BufferedReader(terminal == null
                        ? new InputStreamReader(System.in, StandardCharsets.UTF_8) : terminal.reader());
                PrintWriter output = terminal == null
                        ? new PrintWriter(System.out, true, StandardCharsets.UTF_8) : terminal.writer();
                ConsoleApp app = new ConsoleApp(service, new DesktopBrowser(), input, output);
                runConsole(app, terminal != null, config.cleanupInterval(), errors);
            }
            return 0;
        } catch (IOException | IllegalArgumentException exception) {
            errors.println("Ошибка приложения. " + exception.getMessage());
            return 1;
        }
    }

    private static void runConsole(ConsoleApp app, boolean interactive, Duration interval, PrintWriter errors)
            throws IOException {
        ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "expired-link-cleaner");
            thread.setDaemon(true);
            return thread;
        });
        try {
            cleaner.scheduleWithFixedDelay(() -> {
                try {
                    app.cleanupExpired();
                } catch (IOException exception) {
                    errors.println("Не удалось удалить просроченные ссылки. " + exception.getMessage());
                }
            }, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
            app.run(interactive);
        } finally {
            stopCleaner(cleaner);
        }
    }

    private static void stopCleaner(ScheduledExecutorService cleaner) {
        cleaner.shutdown();
        boolean interrupted = false;
        // Wait for an active cleanup to finish before closing the store.
        while (!cleaner.isTerminated()) {
            try {
                cleaner.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
            } catch (InterruptedException exception) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
