package ru.mephi.shortlinks.core;

import java.net.URI;
import java.time.Duration;

public record LinkPolicy(String shortBase, Duration ttl, int defaultLimit, int maxLimit) {
    public LinkPolicy {
        URI base = WebUrls.parse(shortBase);
        if (base.getRawQuery() != null || base.getRawFragment() != null) {
            throw new IllegalArgumentException("База коротких ссылок не может содержать запрос или фрагмент.");
        }
        shortBase = base.toASCIIString();
        if (!shortBase.endsWith("/")) {
            shortBase += "/";
        }
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Время жизни ссылки должно быть положительным.");
        }
        if (defaultLimit < 1 || maxLimit < defaultLimit) {
            throw new IllegalArgumentException("Лимиты должны удовлетворять условию 1 ≤ лимит по умолчанию ≤ максимум.");
        }
    }
}
