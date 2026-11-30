package ru.mephi.shortlinks.cli;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;

import ru.mephi.shortlinks.core.BrowserOpener;

final class DesktopBrowser implements BrowserOpener {
    @Override
    public void browse(URI target) throws IOException {
        if (!Desktop.isDesktopSupported()) {
            throw new IOException("Открытие браузера недоступно. Запустите приложение в графической среде.");
        }
        try {
            Desktop desktop = Desktop.getDesktop();
            if (!desktop.isSupported(Desktop.Action.BROWSE)) {
                throw new UnsupportedOperationException();
            }
            desktop.browse(target);
        } catch (IOException | UnsupportedOperationException | SecurityException exception) {
            throw new IOException("Не удалось открыть браузер. Проверьте браузер по умолчанию.", exception);
        }
    }
}
