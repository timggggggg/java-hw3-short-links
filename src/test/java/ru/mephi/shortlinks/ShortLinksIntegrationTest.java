package ru.mephi.shortlinks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.mephi.shortlinks.cli.ConsoleApp;
import ru.mephi.shortlinks.core.BrowserOpener;
import ru.mephi.shortlinks.core.Creation;
import ru.mephi.shortlinks.core.Link;
import ru.mephi.shortlinks.core.LinkService;
import ru.mephi.shortlinks.core.Notice;
import ru.mephi.shortlinks.infra.AppConfig;
import ru.mephi.shortlinks.infra.FileLinkStore;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShortLinksIntegrationTest {
    private static final String TARGET = "https://example.org/статья?q=a%20b";
    private static final Pattern OWNER_LINE = Pattern.compile("Ваш UUID ([0-9a-f-]{36})");

    @TempDir
    Path directory;

    @Test
    void cliCreatesAndOpensLinkAndBlocksAfterTheExactLimit() throws IOException {
        AppConfig config = AppConfig.load(directory.resolve("app.properties"));
        List<URI> opened = new ArrayList<>();
        try (FileLinkStore store = new FileLinkStore(config.dataFile())) {
            LinkService service = new LinkService(store, Clock.systemUTC(), config.policy());
            String firstUrl = service.shortUrl("000001");
            String output = runConsole(service, opened::add, """
                    create file:///tmp/report 1
                    create %s 2
                    %s
                    open 000001
                    open 000001
                    list
                    notifications
                    exit
                    """.formatted(TARGET, firstUrl));

            assertTrue(output.contains("Короткая ссылка " + firstUrl), output);
            assertTrue(output.contains("исчерпан лимит переходов"), output);
            assertEquals(2, opened.size());
            assertEquals(URI.create(TARGET), opened.get(0));
            assertEquals(URI.create(TARGET), opened.get(1));
            Link link = service.list(ownerFrom(output)).get(0);
            assertEquals(2, link.visits());
            assertEquals(1, service.notifications(link.owner()).size());
        }
    }

    @Test
    void twoOwnersCanResumeAndManageOnlyTheirOwnLinksAfterRestart() throws IOException {
        AppConfig config = AppConfig.load(directory.resolve("app.properties"));
        UUID firstOwner;
        UUID secondOwner;
        String firstCode;
        String secondCode;
        try (FileLinkStore store = new FileLinkStore(config.dataFile())) {
            LinkService service = new LinkService(store, Clock.systemUTC(), config.policy());
            String newOwners = runConsole(service, target -> { }, """
                    create https://example.org/shared 1
                    create https://example.org/another
                    logout
                    create https://example.org/shared 2
                    exit
                    """);
            List<UUID> owners = OWNER_LINE.matcher(newOwners).results()
                    .map(match -> UUID.fromString(match.group(1)))
                    .toList();
            assertEquals(2, owners.size(), newOwners);
            firstOwner = owners.get(0);
            secondOwner = owners.get(1);
            assertNotEquals(firstOwner, secondOwner);
            assertEquals(2, service.list(firstOwner).size());
            firstCode = service.list(firstOwner).get(0).code();
            secondCode = service.list(secondOwner).get(0).code();
            assertNotEquals(firstCode, secondCode);
            service.open(firstCode, target -> { });
        }

        try (FileLinkStore store = new FileLinkStore(config.dataFile())) {
            LinkService service = new LinkService(store, Clock.systemUTC(), config.policy());
            String output = runConsole(service, target -> { }, """
                    use %s
                    edit %s limit=4
                    delete %s
                    use %s
                    edit %s limit=4 url=https://example.org/updated
                    delete %s
                    exit
                    """.formatted(secondOwner, firstCode, firstCode, firstOwner, firstCode, secondCode));

            assertTrue(output.contains("может только её владелец"), output);
            Link edited = service.list(firstOwner).get(0);
            assertEquals(firstCode, edited.code());
            assertEquals(4, edited.limit());
            assertEquals(1, edited.visits());
            assertEquals(URI.create("https://example.org/updated"), edited.target());
            assertEquals(secondCode, service.list(secondOwner).get(0).code());
            assertEquals(Notice.Reason.LIMIT_REACHED, service.notifications(firstOwner).get(0).reason());
            assertTrue(service.notifications(secondOwner).isEmpty());
        }
    }

    @Test
    void cleanupRemovesDestinationAndPersistsExpiryNotification() throws IOException {
        Path configPath = directory.resolve("custom.properties");
        Files.writeString(configPath, """
                short.base=https://short.example/links
                link.ttl=PT2S
                link.defaultLimit=3
                link.maxLimit=5
                cleanup.interval=PT0.1S
                data.file=data/links.properties
                """);
        AppConfig config = AppConfig.load(configPath);
        assertEquals(Duration.ofMillis(100), config.cleanupInterval());
        assertEquals(directory.resolve("data/links.properties"), config.dataFile());
        AdjustableClock clock = new AdjustableClock();
        Creation creation;
        try (FileLinkStore store = new FileLinkStore(config.dataFile())) {
            LinkService service = new LinkService(store, clock, config.policy());
            creation = service.create(null, TARGET, null);
            assertEquals(3, creation.link().limit());
            assertEquals("https://short.example/links/000001", service.shortUrl(creation.link().code()));

            clock.advance(Duration.ofSeconds(2));
            ConsoleApp console = new ConsoleApp(service, target -> { },
                    new BufferedReader(new StringReader("")), new PrintWriter(new StringWriter()));
            console.cleanupExpired();
            assertTrue(store.load().links().isEmpty());
            assertFalse(Files.readString(config.dataFile()).contains("example.org"));
        }
        try (FileLinkStore store = new FileLinkStore(config.dataFile())) {
            LinkService service = new LinkService(store, clock, config.policy());
            List<URI> opened = new ArrayList<>();
            String output = runConsole(service, opened::add, """
                    use %s
                    open %s
                    notifications
                    exit
                    """.formatted(creation.owner(), creation.link().code()));

            assertTrue(opened.isEmpty());
            assertTrue(output.contains("истёк срок действия"), output);
            assertEquals(List.of(new Notice(creation.link().code(), Notice.Reason.EXPIRED,
                    creation.link().expiresAt())), service.notifications(creation.owner()));
        }
    }

    @Test
    void aSecondInstanceCannotWriteUntilTheFirstReleasesTheStore() throws IOException {
        Path data = directory.resolve("links.properties");
        try (FileLinkStore first = new FileLinkStore(data)) {
            assertTrue(first.load().links().isEmpty());
            assertThrows(IOException.class, () -> new FileLinkStore(data).close());
        }
        try (FileLinkStore second = new FileLinkStore(data)) {
            assertTrue(second.load().links().isEmpty());
        }
    }

    private static String runConsole(LinkService service, BrowserOpener browser, String commands) throws IOException {
        StringWriter transcript = new StringWriter();
        ConsoleApp console = new ConsoleApp(service, browser, new BufferedReader(new StringReader(commands)),
                new PrintWriter(transcript));
        console.run();
        return transcript.toString();
    }

    private static UUID ownerFrom(String transcript) {
        Matcher matcher = OWNER_LINE.matcher(transcript);
        assertTrue(matcher.find(), transcript);
        return UUID.fromString(matcher.group(1));
    }

    private static final class AdjustableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T12:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }
    }
}
