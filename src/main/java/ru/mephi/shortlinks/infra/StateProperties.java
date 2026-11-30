package ru.mephi.shortlinks.infra;

import ru.mephi.shortlinks.core.Link;
import ru.mephi.shortlinks.core.Notice;
import ru.mephi.shortlinks.core.ShortCode;
import ru.mephi.shortlinks.core.State;
import ru.mephi.shortlinks.core.WebUrls;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

final class StateProperties {
    private static final String VERSION = "1";

    private StateProperties() {
    }

    static Properties encode(State state) {
        Properties output = new Properties();
        output.setProperty("version", VERSION);
        output.setProperty("nextId", Long.toString(state.nextId()));

        List<UUID> owners = state.owners().stream().sorted().toList();
        output.setProperty("owner.count", Integer.toString(owners.size()));
        for (int i = 0; i < owners.size(); i++) {
            output.setProperty("owner." + i, owners.get(i).toString());
        }

        List<Link> links = state.links().values().stream().sorted(Comparator.comparing(Link::code)).toList();
        output.setProperty("link.count", Integer.toString(links.size()));
        for (int i = 0; i < links.size(); i++) {
            String prefix = "link." + i + ".";
            Link link = links.get(i);
            output.setProperty(prefix + "code", link.code());
            output.setProperty(prefix + "owner", link.owner().toString());
            output.setProperty(prefix + "target", link.target().toString());
            output.setProperty(prefix + "limit", Integer.toString(link.limit()));
            output.setProperty(prefix + "visits", Integer.toString(link.visits()));
            output.setProperty(prefix + "expiresAt", link.expiresAt().toString());
        }

        output.setProperty("expired.count", Integer.toString(state.expired().size()));
        int expiredIndex = 0;
        for (Map.Entry<String, Instant> expired : new TreeMap<>(state.expired()).entrySet()) {
            String prefix = "expired." + expiredIndex++ + ".";
            output.setProperty(prefix + "code", expired.getKey());
            output.setProperty(prefix + "expiresAt", expired.getValue().toString());
        }

        output.setProperty("history.count", Integer.toString(state.notices().size()));
        int historyIndex = 0;
        for (Map.Entry<UUID, List<Notice>> history : new TreeMap<>(state.notices()).entrySet()) {
            String prefix = "history." + historyIndex++ + ".";
            output.setProperty(prefix + "owner", history.getKey().toString());
            List<Notice> notices = history.getValue();
            output.setProperty(prefix + "count", Integer.toString(notices.size()));
            for (int i = 0; i < notices.size(); i++) {
                Notice notice = notices.get(i);
                String item = prefix + "notice." + i + ".";
                output.setProperty(item + "code", notice.code());
                output.setProperty(item + "reason", notice.reason().name());
                output.setProperty(item + "time", notice.time().toString());
            }
        }
        return output;
    }

    static State decode(Properties input) {
        if (!VERSION.equals(take(input, "version"))) {
            throw new IllegalArgumentException("Неизвестная версия формата данных.");
        }
        long nextId = Long.parseLong(take(input, "nextId"));
        if (nextId < 1) {
            throw new IllegalArgumentException("Некорректный следующий идентификатор ссылки.");
        }

        Set<UUID> owners = new HashSet<>();
        int ownerCount = number(input, "owner.count", 0);
        for (int i = 0; i < ownerCount; i++) {
            UUID owner = uuid(input, "owner." + i);
            if (!owners.add(owner)) {
                throw new IllegalArgumentException("Повторяющийся UUID владельца " + owner);
            }
        }

        Map<String, Link> links = new HashMap<>();
        int linkCount = number(input, "link.count", 0);
        for (int i = 0; i < linkCount; i++) {
            String prefix = "link." + i + ".";
            String code = code(input, prefix + "code", nextId);
            UUID owner = owner(input, prefix + "owner", owners);
            URI target = WebUrls.parse(take(input, prefix + "target"));
            int limit = number(input, prefix + "limit", 1);
            int visits = number(input, prefix + "visits", 0);
            Instant expiresAt = Instant.parse(take(input, prefix + "expiresAt"));
            if (visits > limit) {
                throw new IllegalArgumentException("Число переходов превышает лимит ссылки " + code);
            }
            Link link = new Link(code, owner, target, limit, visits, expiresAt);
            if (links.putIfAbsent(code, link) != null) {
                throw new IllegalArgumentException("Повторяющийся код ссылки " + code);
            }
        }

        Map<String, Instant> expired = new HashMap<>();
        int expiredCount = number(input, "expired.count", 0);
        for (int i = 0; i < expiredCount; i++) {
            String prefix = "expired." + i + ".";
            String code = code(input, prefix + "code", nextId);
            Instant expiresAt = Instant.parse(take(input, prefix + "expiresAt"));
            if (links.containsKey(code) || expired.putIfAbsent(code, expiresAt) != null) {
                throw new IllegalArgumentException("Повторяющийся код ссылки " + code);
            }
        }

        Map<UUID, List<Notice>> histories = new HashMap<>();
        int historyCount = number(input, "history.count", 0);
        for (int i = 0; i < historyCount; i++) {
            String prefix = "history." + i + ".";
            UUID owner = owner(input, prefix + "owner", owners);
            int noticeCount = number(input, prefix + "count", 0);
            List<Notice> notices = new ArrayList<>();
            for (int j = 0; j < noticeCount; j++) {
                String item = prefix + "notice." + j + ".";
                String code = code(input, item + "code", nextId);
                Notice.Reason reason = Notice.Reason.valueOf(take(input, item + "reason"));
                Instant time = Instant.parse(take(input, item + "time"));
                notices.add(new Notice(code, reason, time));
            }
            if (histories.putIfAbsent(owner, notices) != null) {
                throw new IllegalArgumentException("Повторяющаяся история уведомлений владельца " + owner);
            }
        }

        if (!input.isEmpty()) {
            throw new IllegalArgumentException("Неизвестный параметр " + input.stringPropertyNames().iterator().next());
        }
        return new State(nextId, owners, links, expired, histories);
    }

    private static String take(Properties input, String key) {
        String value = (String) input.remove(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Отсутствует значение " + key);
        }
        return value;
    }

    private static int number(Properties input, String key, int minimum) {
        int value = Integer.parseInt(take(input, key));
        if (value < minimum) {
            throw new IllegalArgumentException("Некорректное значение " + key);
        }
        return value;
    }

    private static UUID uuid(Properties input, String key) {
        String raw = take(input, key);
        UUID parsed = UUID.fromString(raw);
        if (!parsed.toString().equalsIgnoreCase(raw)) {
            throw new IllegalArgumentException("Некорректный UUID в " + key);
        }
        return parsed;
    }

    private static UUID owner(Properties input, String key, Set<UUID> owners) {
        UUID owner = uuid(input, key);
        if (!owners.contains(owner)) {
            throw new IllegalArgumentException("Неизвестный UUID владельца " + owner);
        }
        return owner;
    }

    private static String code(Properties input, String key, long nextId) {
        String code = take(input, key);
        if (!ShortCode.isIssued(code, nextId)) {
            throw new IllegalArgumentException("Некорректный код ссылки " + code);
        }
        return code;
    }
}
