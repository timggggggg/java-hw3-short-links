package ru.mephi.shortlinks.core;

import java.io.IOException;

public interface LinkStore {
    State load() throws IOException;

    // A failed save must leave the previously stored state intact.
    void save(State state) throws IOException;
}
