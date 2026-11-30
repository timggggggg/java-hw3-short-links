package ru.mephi.shortlinks.core;

import java.net.URI;
import java.net.URISyntaxException;

public final class WebUrls {
    private WebUrls() {
    }

    public static URI parse(String text) {
        try {
            URI uri = new URI(text);
            if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getPort() != 0 && uri.getPort() <= 65_535) {
                return uri;
            }
        } catch (URISyntaxException exception) {
            // Report the same error for invalid syntax and unsupported URLs.
        }
        throw new LinkException("Введите корректный абсолютный URL с http:// или https:// без логина и пароля.");
    }
}
