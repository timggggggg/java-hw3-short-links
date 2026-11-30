package ru.mephi.shortlinks.core;

import java.util.UUID;

public record Creation(UUID owner, Link link) {
}
