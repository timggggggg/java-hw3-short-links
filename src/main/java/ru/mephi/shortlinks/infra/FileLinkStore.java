package ru.mephi.shortlinks.infra;

import ru.mephi.shortlinks.core.LinkException;
import ru.mephi.shortlinks.core.LinkStore;
import ru.mephi.shortlinks.core.State;

import java.io.IOException;
import java.io.Writer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.DateTimeException;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class FileLinkStore implements LinkStore, AutoCloseable {
    private static final Set<Path> OPEN_LOCK_FILES = ConcurrentHashMap.newKeySet();

    private final Path dataFile;
    private final Path lockFile;
    private final FileChannel lockChannel;
    private final FileLock lock;

    public FileLinkStore(Path dataFile) throws IOException {
        this.dataFile = dataFile.toAbsolutePath().normalize();
        if (this.dataFile.getFileName() == null) {
            throw new IOException("Укажите имя файла данных.");
        }
        lockFile = prepareLockFile(this.dataFile);
        // Closing a second channel for the same file can release the first lock on some systems.
        if (!OPEN_LOCK_FILES.add(lockFile)) {
            throw alreadyOpen(lockFile);
        }
        FileChannel channel = null;
        try {
            channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
            lock = acquireLock(channel, lockFile);
        } catch (IOException | RuntimeException exception) {
            try {
                if (channel != null) {
                    channel.close();
                }
            } catch (IOException closeFailure) {
                exception.addSuppressed(closeFailure);
            } finally {
                OPEN_LOCK_FILES.remove(lockFile);
            }
            throw exception;
        }
        lockChannel = channel;
    }

    private static Path prepareLockFile(Path dataFile) throws IOException {
        Path path = dataFile.resolveSibling(dataFile.getFileName() + ".lock");
        try {
            Files.createDirectories(dataFile.getParent());
            try {
                Files.createFile(path);
            } catch (FileAlreadyExistsException exception) {
                // Keep the same lock file across runs and data file replacements.
            }
            return path.toRealPath();
        } catch (IOException exception) {
            throw new IOException("Не удалось подготовить файл блокировки " + path, exception);
        }
    }

    private static FileLock acquireLock(FileChannel channel, Path lockFile) throws IOException {
        FileLock acquired;
        try {
            acquired = channel.tryLock();
        } catch (OverlappingFileLockException exception) {
            acquired = null;
        } catch (IOException exception) {
            throw new IOException("Не удалось заблокировать хранилище. Файл блокировки " + lockFile, exception);
        }
        if (acquired == null) {
            throw alreadyOpen(lockFile);
        }
        return acquired;
    }

    private static IOException alreadyOpen(Path lockFile) {
        return new IOException("Хранилище уже открыто. Файл блокировки " + lockFile);
    }

    @Override
    public synchronized State load() throws IOException {
        ensureOpen();
        try {
            return StateProperties.decode(StrictProperties.read(dataFile));
        } catch (NoSuchFileException exception) {
            return State.empty();
        } catch (IllegalArgumentException | DateTimeException | LinkException exception) {
            throw new IOException("Повреждён файл данных " + dataFile + ". " + exception.getMessage(), exception);
        } catch (IOException exception) {
            throw new IOException("Не удалось прочитать файл данных " + dataFile + ". " + exception.getMessage(),
                    exception);
        }
    }

    @Override
    public synchronized void save(State state) throws IOException {
        ensureOpen();
        Properties properties = StateProperties.encode(state);
        Path temporary = null;
        try {
            temporary = Files.createTempFile(dataFile.getParent(), ".short-links-", ".tmp");
            try (FileChannel contents = FileChannel.open(temporary, StandardOpenOption.WRITE);
                 Writer writer = Channels.newWriter(contents, StandardCharsets.UTF_8)) {
                properties.store(writer, "Данные приложения коротких ссылок");
                writer.flush();
                contents.force(true);
            }
            Files.move(temporary, dataFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException exception) {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException cleanupFailure) {
                    exception.addSuppressed(cleanupFailure);
                }
            }
            String message = "Не удалось сохранить файл данных " + dataFile + ".";
            if (exception instanceof AtomicMoveNotSupportedException) {
                message += " Файловая система не поддерживает атомарную замену файла.";
            } else {
                message += " " + exception.getMessage();
            }
            throw new IOException(message, exception);
        }
    }

    private void ensureOpen() throws IOException {
        if (!lock.isValid()) {
            throw new IOException("Хранилище закрыто.");
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (lockChannel.isOpen()) {
            try {
                lockChannel.close();
            } finally {
                OPEN_LOCK_FILES.remove(lockFile);
            }
        }
    }
}
