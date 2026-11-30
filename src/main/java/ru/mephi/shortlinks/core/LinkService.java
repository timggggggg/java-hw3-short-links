package ru.mephi.shortlinks.core;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class LinkService {
    private final LinkStore store;
    private final Clock clock;
    private final LinkPolicy policy;
    private State state;

    public LinkService(LinkStore store, Clock clock, LinkPolicy policy) throws IOException {
        this.store = store;
        this.clock = clock;
        this.policy = policy;
        state = store.load();
        purgeExpired();
    }

    public synchronized Creation create(UUID owner, String url, Integer limit) throws IOException {
        Instant now = clock.instant();
        purgeExpired(now);
        URI target = WebUrls.parse(url);
        int visitLimit = limit == null ? policy.defaultLimit() : validateLimit(limit);
        Set<UUID> owners = new HashSet<>(state.owners());
        if (owner == null) {
            do {
                owner = UUID.randomUUID();
            } while (!owners.add(owner));
        } else {
            requireUser(owner);
        }

        long id = state.nextId();
        if (id == Long.MAX_VALUE) {
            throw new LinkException("Исчерпан диапазон идентификаторов коротких ссылок.");
        }
        Link link = new Link(ShortCode.encode(id), owner, target, visitLimit, 0, now.plus(policy.ttl()));
        Map<String, Link> links = new HashMap<>(state.links());
        links.put(link.code(), link);
        commit(new State(id + 1, owners, links, state.expired(), state.notices()));
        return new Creation(owner, link);
    }

    public synchronized void requireUser(UUID owner) {
        if (owner == null) {
            throw new LinkException("Создайте ссылку или выберите владельца командой use <UUID>.");
        }
        if (!state.owners().contains(owner)) {
            throw new LinkException("Пользователь с таким UUID не найден.");
        }
    }

    public synchronized List<Link> list(UUID owner) throws IOException {
        requireUser(owner);
        purgeExpired();
        return state.links().values().stream()
                .filter(link -> link.owner().equals(owner))
                .sorted(Comparator.comparing(Link::expiresAt).thenComparing(Link::code))
                .toList();
    }

    public synchronized Link edit(UUID owner, String reference, Integer limit, String url) throws IOException {
        requireUser(owner);
        purgeExpired();
        Link current = ownedLink(owner, reference);
        int newLimit = current.limit();
        if (limit != null) {
            newLimit = validateLimit(limit);
            if (newLimit <= current.visits()) {
                throw new LinkException("Новый лимит должен превышать число переходов: " + current.visits() + ".");
            }
        }
        URI target = url == null ? current.target() : WebUrls.parse(url);
        Link edited = new Link(current.code(), owner, target, newLimit, current.visits(), current.expiresAt());
        if (!edited.equals(current)) {
            Map<String, Link> links = new HashMap<>(state.links());
            links.put(edited.code(), edited);
            commit(new State(state.nextId(), state.owners(), links, state.expired(), state.notices()));
        }
        return edited;
    }

    public synchronized void delete(UUID owner, String reference) throws IOException {
        requireUser(owner);
        purgeExpired();
        Link link = ownedLink(owner, reference);
        Map<String, Link> links = new HashMap<>(state.links());
        links.remove(link.code());
        commit(new State(state.nextId(), state.owners(), links, state.expired(), state.notices()));
    }

    public synchronized Visit open(String reference, BrowserOpener opener) throws IOException {
        Instant now = clock.instant();
        purgeExpired(now);
        Link current = findLink(reference);
        if (current.visits() >= current.limit()) {
            throw new LinkException("Лимит переходов исчерпан. Попросите владельца увеличить лимит или создать новую ссылку.");
        }

        Link visited = new Link(current.code(), current.owner(), current.target(), current.limit(),
                current.visits() + 1, current.expiresAt());
        boolean exhausted = visited.visits() == visited.limit();
        State previous = state;
        Map<String, Link> links = new HashMap<>(state.links());
        links.put(visited.code(), visited);
        Map<UUID, List<Notice>> notices = new HashMap<>(state.notices());
        if (exhausted) {
            addNotice(notices, visited, Notice.Reason.LIMIT_REACHED, now);
        }
        // Reserve the visit before handing off the URL so a failed write cannot allow an extra launch.
        commit(new State(state.nextId(), state.owners(), links, state.expired(), notices));
        try {
            opener.browse(visited.target());
        } catch (IOException browserFailure) {
            try {
                commit(previous);
            } catch (IOException saveFailure) {
                IOException rollbackFailure = new IOException(
                        "Браузер не запустился, а хранилище не смогло отменить учёт перехода.", saveFailure);
                rollbackFailure.addSuppressed(browserFailure);
                throw rollbackFailure;
            }
            throw browserFailure;
        }
        return new Visit(visited, exhausted);
    }

    public synchronized List<Notice> notifications(UUID owner) throws IOException {
        requireUser(owner);
        purgeExpired();
        return state.notices().getOrDefault(owner, List.of());
    }

    public synchronized void purgeExpired() throws IOException {
        purgeExpired(clock.instant());
    }

    public String shortUrl(String code) {
        return policy.shortBase() + code;
    }

    private void purgeExpired(Instant now) throws IOException {
        List<Link> due = state.links().values().stream()
                .filter(link -> !link.expiresAt().isAfter(now))
                .sorted(Comparator.comparing(Link::expiresAt).thenComparing(Link::code))
                .toList();
        if (due.isEmpty()) {
            return;
        }
        Map<String, Link> links = new HashMap<>(state.links());
        Map<String, Instant> expired = new HashMap<>(state.expired());
        Map<UUID, List<Notice>> notices = new HashMap<>(state.notices());
        for (Link link : due) {
            links.remove(link.code());
            expired.put(link.code(), link.expiresAt());
            addNotice(notices, link, Notice.Reason.EXPIRED, link.expiresAt());
        }
        commit(new State(state.nextId(), state.owners(), links, expired, notices));
    }

    private static void addNotice(Map<UUID, List<Notice>> notices, Link link, Notice.Reason reason, Instant time) {
        List<Notice> entries = new ArrayList<>(notices.getOrDefault(link.owner(), List.of()));
        entries.add(new Notice(link.code(), reason, time));
        notices.put(link.owner(), entries);
    }

    private Link ownedLink(UUID owner, String reference) {
        Link link = findLink(reference);
        if (!link.owner().equals(owner)) {
            throw new LinkException("Изменять и удалять ссылку может только её владелец.");
        }
        return link;
    }

    private Link findLink(String reference) {
        String code = reference.startsWith(policy.shortBase())
                ? reference.substring(policy.shortBase().length()) : reference;
        if (!ShortCode.hasValidFormat(code)) {
            throw new LinkException("Введите короткую ссылку с базой " + policy.shortBase() + " или её код.");
        }
        Link link = state.links().get(code);
        if (link != null) {
            return link;
        }
        if (state.expired().containsKey(code)) {
            throw new LinkException("Срок действия ссылки истёк. Создайте новую короткую ссылку.");
        }
        throw new LinkException("Короткая ссылка не найдена.");
    }

    private int validateLimit(int limit) {
        if (limit < 1 || limit > policy.maxLimit()) {
            throw new LinkException("Укажите лимит от 1 до " + policy.maxLimit() + ".");
        }
        return limit;
    }

    private void commit(State updated) throws IOException {
        store.save(updated);
        state = updated;
    }

}
