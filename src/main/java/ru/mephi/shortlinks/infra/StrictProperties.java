package ru.mephi.shortlinks.infra;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

final class StrictProperties extends Properties {
    private static final long serialVersionUID = 1L;

    static Properties read(Path path) throws IOException {
        Properties properties = new StrictProperties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    @Override
    public synchronized Object put(Object key, Object value) {
        if (containsKey(key)) {
            throw new IllegalArgumentException("Повторяющийся параметр " + key);
        }
        return super.put(key, value);
    }
}
