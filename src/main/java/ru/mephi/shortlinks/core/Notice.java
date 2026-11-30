package ru.mephi.shortlinks.core;

import java.time.Instant;

public record Notice(String code, Reason reason, Instant time) {
    public enum Reason {
        LIMIT_REACHED,
        EXPIRED
    }
}
