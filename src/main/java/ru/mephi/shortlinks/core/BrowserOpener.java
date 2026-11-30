package ru.mephi.shortlinks.core;

import java.io.IOException;
import java.net.URI;

@FunctionalInterface
public interface BrowserOpener {
    void browse(URI target) throws IOException;
}
