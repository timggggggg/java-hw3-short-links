package ru.mephi.shortlinks.core;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

public record Link(String code, UUID owner, URI target, int limit, int visits, Instant expiresAt) {
}
