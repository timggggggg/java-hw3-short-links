package ru.mephi.shortlinks.core;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public record State(long nextId, Set<UUID> owners, Map<String, Link> links,
                    Map<String, Instant> expired, Map<UUID, List<Notice>> notices) {
    public State {
        owners = Set.copyOf(owners);
        links = Map.copyOf(links);
        expired = Map.copyOf(expired);
        Map<UUID, List<Notice>> history = new HashMap<>();
        notices.forEach((owner, entries) -> history.put(owner, List.copyOf(entries)));
        notices = Map.copyOf(history);
    }

    public static State empty() {
        return new State(1, Set.of(), Map.of(), Map.of(), Map.of());
    }
}
