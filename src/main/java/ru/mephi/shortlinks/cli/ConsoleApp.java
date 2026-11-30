package ru.mephi.shortlinks.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import ru.mephi.shortlinks.core.BrowserOpener;
import ru.mephi.shortlinks.core.Creation;
import ru.mephi.shortlinks.core.Link;
import ru.mephi.shortlinks.core.LinkException;
import ru.mephi.shortlinks.core.LinkService;
import ru.mephi.shortlinks.core.Notice;
import ru.mephi.shortlinks.core.Visit;

/** Runs a console session with a replaceable browser and text streams. */
public final class ConsoleApp {
    private static final Pattern SHORT_CODE = Pattern.compile("[0-9A-Za-z]{6,}");
    private static final String EDIT_USAGE = "edit <ссылка|код> limit=<лимит> и/или url=<URL>";
    private static final String HELP = """
            Команды
              create <URL> [лимит]                        Создать ссылку
              open <ссылка|код>                          Открыть ссылку в браузере
              list                                      Показать свои ссылки
              edit <ссылка|код> limit=<лимит>             Изменить лимит
              edit <ссылка|код> url=<URL>                 Изменить адрес назначения
              delete <ссылка|код>                        Удалить свою ссылку
              notifications                             Показать историю уведомлений
              whoami                                    Показать свой UUID
              use <UUID>                                Выбрать существующего пользователя
              new                                       Завершить сеанс и создать нового пользователя при следующем create
              logout                                    Завершить сеанс
              help                                      Показать команды
              exit                                      Выйти из приложения

            Короткую ссылку или её код можно ввести без команды open.
            Сохраните UUID, чтобы управлять своими ссылками после перезапуска.
            Можно изменить лимит и адрес одной командой.

            Примеры
              create https://example.org/docs 3
              open 000001
              edit 000001 limit=5 url=https://example.org/new
            """;

    private final LinkService service;
    private final BrowserOpener browser;
    private final BufferedReader input;
    private final PrintWriter output;

    private UUID owner;
    private int displayedNotices;

    public ConsoleApp(LinkService service, BrowserOpener browser, BufferedReader input, PrintWriter output) {
        this.service = service;
        this.browser = browser;
        this.input = input;
        this.output = output;
    }

    public void run() throws IOException {
        run(false);
    }

    void run(boolean interactive) throws IOException {
        if (interactive) {
            output.println("Сокращение ссылок. Введите help, чтобы посмотреть команды.");
        }
        while (true) {
            if (interactive) {
                output.print("> ");
                output.flush();
            }
            String line = input.readLine();
            if (line == null || !execute(line.strip())) {
                return;
            }
        }
    }

    /** Removes expired links even while the console is idle. */
    public synchronized void cleanupExpired() throws IOException {
        service.purgeExpired();
        showNewNotices();
        output.flush();
    }

    private synchronized boolean execute(String line) {
        if (line.isEmpty()) {
            return true;
        }
        try {
            if (!dispatch(line.split("\\s+"))) {
                return false;
            }
        } catch (LinkException | IllegalArgumentException exception) {
            output.println("Ошибка. " + exception.getMessage());
        } catch (IOException exception) {
            output.println("Не удалось выполнить команду. " + exception.getMessage());
        }
        try {
            showNewNotices();
        } catch (IOException exception) {
            output.println("Не удалось прочитать уведомления. " + exception.getMessage());
        }
        output.flush();
        return true;
    }

    private boolean dispatch(String[] arguments) throws IOException {
        switch (arguments[0].toLowerCase(Locale.ROOT)) {
            case "help" -> {
                requireCount(arguments, 1, "help");
                output.print(HELP);
            }
            case "create" -> create(arguments);
            case "use" -> use(arguments);
            case "whoami" -> {
                requireCount(arguments, 1, "whoami");
                printOwner(requireOwner());
            }
            case "new", "logout" -> {
                requireCount(arguments, 1, arguments[0]);
                owner = null;
                displayedNotices = 0;
                output.println("Сеанс завершён. Используйте create для создания нового пользователя или use для входа по UUID.");
            }
            case "list" -> list(arguments);
            case "edit" -> edit(arguments);
            case "delete" -> {
                requireCount(arguments, 2, "delete <ссылка|код>");
                service.delete(requireOwner(), arguments[1]);
                output.println("Ссылка удалена.");
            }
            case "open" -> {
                requireCount(arguments, 2, "open <ссылка|код>");
                open(arguments[1]);
            }
            case "notifications" -> notifications(arguments);
            case "exit" -> {
                requireCount(arguments, 1, "exit");
                return false;
            }
            default -> {
                if (arguments.length == 1 && isShortReference(arguments[0])) {
                    open(arguments[0]);
                } else {
                    throw new IllegalArgumentException("Неизвестная команда. Введите help для списка команд.");
                }
            }
        }
        return true;
    }

    private void create(String[] arguments) throws IOException {
        if (arguments.length < 2 || arguments.length > 3) {
            throw usage("create <URL> [лимит]");
        }
        Integer limit = arguments.length == 3 ? parseLimit(arguments[2]) : null;
        Creation creation = service.create(owner, arguments[1], limit);
        if (owner == null) {
            owner = creation.owner();
            printOwner(owner);
        }
        output.println("Короткая ссылка " + service.shortUrl(creation.link().code()));
        output.println("Действует до " + creation.link().expiresAt());
    }

    private void use(String[] arguments) {
        requireCount(arguments, 2, "use <UUID>");
        UUID requested;
        try {
            requested = UUID.fromString(arguments[1]);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Введите UUID в формате 00000000-0000-0000-0000-000000000000.");
        }
        if (!requested.toString().equalsIgnoreCase(arguments[1])) {
            throw new IllegalArgumentException("Введите UUID в формате 00000000-0000-0000-0000-000000000000.");
        }
        service.requireUser(requested);
        if (!requested.equals(owner)) {
            owner = requested;
            displayedNotices = 0;
        }
        printOwner(owner);
    }

    private void list(String[] arguments) throws IOException {
        requireCount(arguments, 1, "list");
        List<Link> links = service.list(requireOwner());
        if (links.isEmpty()) {
            output.println("У вас пока нет ссылок.");
        }
        links.forEach(this::printLink);
    }

    private void edit(String[] arguments) throws IOException {
        if (arguments.length < 3 || arguments.length > 4) {
            throw usage(EDIT_USAGE);
        }
        Integer limit = null;
        String target = null;
        for (int index = 2; index < arguments.length; index++) {
            String[] option = arguments[index].split("=", 2);
            if (option.length != 2 || option[1].isEmpty()) {
                throw usage(EDIT_USAGE);
            }
            if (option[0].equals("limit") && limit == null) {
                limit = parseLimit(option[1]);
            } else if (option[0].equals("url") && target == null) {
                target = option[1];
            } else {
                throw usage(EDIT_USAGE);
            }
        }
        Link link = service.edit(requireOwner(), arguments[1], limit, target);
        output.println("Ссылка обновлена.");
        printLink(link);
    }

    private void open(String reference) throws IOException {
        Visit visit = service.open(reference, browser);
        output.println("Открываю " + visit.link().target().toASCIIString());
        if (visit.exhausted() && !visit.link().owner().equals(owner)) {
            output.println("Выполнен последний переход по ссылке, исчерпан лимит переходов.");
        }
    }

    private void notifications(String[] arguments) throws IOException {
        requireCount(arguments, 1, "notifications");
        List<Notice> notices = service.notifications(requireOwner());
        if (notices.isEmpty()) {
            output.println("У вас пока нет уведомлений.");
        }
        notices.forEach(this::printNotice);
        displayedNotices = notices.size();
    }

    private void showNewNotices() throws IOException {
        if (owner == null) {
            return;
        }
        List<Notice> notices = service.notifications(owner);
        for (int index = displayedNotices; index < notices.size(); index++) {
            printNotice(notices.get(index));
        }
        displayedNotices = notices.size();
    }

    private void printNotice(Notice notice) {
        String reason = switch (notice.reason()) {
            case LIMIT_REACHED -> "исчерпан лимит переходов";
            case EXPIRED -> "истёк срок действия, ссылка удалена";
        };
        output.printf("Уведомление %s • %s • %s. Создайте новую ссылку командой create.%n",
                notice.time(), service.shortUrl(notice.code()), reason);
    }

    private void printLink(Link link) {
        String status = link.visits() == link.limit() ? " • исчерпан лимит переходов" : "";
        output.printf("%s → %s • Переходов %d из %d • Действует до %s%s%n",
                service.shortUrl(link.code()), link.target().toASCIIString(), link.visits(), link.limit(),
                link.expiresAt(), status);
    }

    private void printOwner(UUID id) {
        output.println("Ваш UUID " + id);
    }

    private UUID requireOwner() {
        if (owner == null) {
            throw new IllegalArgumentException("Сначала создайте ссылку командой create или выберите UUID командой use.");
        }
        return owner;
    }

    private static boolean isShortReference(String value) {
        return SHORT_CODE.matcher(value).matches() || value.contains("://");
    }

    private static int parseLimit(String value) {
        try {
            int limit = Integer.parseInt(value);
            if (limit > 0) {
                return limit;
            }
        } catch (NumberFormatException ignored) {
            // Report the same input error for non-integers and values outside the supported range.
        }
        throw new IllegalArgumentException("Лимит должен быть целым положительным числом.");
    }

    private static void requireCount(String[] arguments, int count, String syntax) {
        if (arguments.length != count) {
            throw usage(syntax);
        }
    }

    private static IllegalArgumentException usage(String syntax) {
        return new IllegalArgumentException("Используйте " + syntax);
    }
}
