package ru.mephi.shortlinks.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class LinkServiceTest {
    private static final String TARGET = "https://example.com/java/http-client?q=one%20two#usage";
    private static final String NEW_TARGET = "https://example.net/new-target";
    private static final Duration TTL = Duration.ofHours(1);
    private final MemoryStore store = new MemoryStore();
    private final MutableClock clock = new MutableClock();
    private final LinkService service = new LinkService(
            store, clock, new LinkPolicy("https://sho.rt/l", TTL, 3, 10));

    LinkServiceTest() throws IOException {
    }

    @Test
    void differentOwnersGetDifferentShortLinksForSameTarget() throws IOException {
        Creation alice = create(null, null);
        Creation bob = create(null, null);

        assertNotEquals(alice.owner(), bob.owner());
        assertNotEquals(alice.link().code(), bob.link().code());
        assertTrue(reference(alice).startsWith("https://sho.rt/l/"));
        assertEquals(alice.link().target(), bob.link().target());
    }

    @Test
    void ownerKeepsUuidAndCanManageMultipleLinks() throws IOException {
        Creation first = create(null, null);
        Creation second = create(first.owner(), null);
        Creation other = create(null, null);

        assertEquals(first.owner(), second.owner());
        assertNotEquals(first.link().code(), second.link().code());
        assertEquals(2, service.list(first.owner()).size());
        assertTrue(service.list(first.owner()).containsAll(List.of(first.link(), second.link())));
        assertEquals(List.of(other.link()), service.list(other.owner()));
        service.requireUser(first.owner());
    }

    @Test
    void unknownUuidCannotClaimProfileOrCreateLinks() {
        UUID unknown = UUID.randomUUID();

        assertThrows(LinkException.class, () -> service.requireUser(unknown));
        assertThrows(LinkException.class, () -> create(unknown, 1));
        assertTrue(store.state.owners().isEmpty());
    }

    @Test
    void usesDefaultLimitAndEnforcesConfiguredBounds() throws IOException {
        assertThrows(LinkException.class, () -> create(null, 0));
        assertThrows(LinkException.class, () -> create(null, 11));
        assertTrue(store.state.owners().isEmpty());

        Creation first = create(null, null);
        assertEquals(3, first.link().limit());
        assertEquals(1, create(first.owner(), 1).link().limit());
        assertEquals(10, create(first.owner(), 10).link().limit());
    }

    @Test
    void rejectsMalformedAndUnsupportedTargetUrls() {
        for (String url : List.of("example.com", "file:///local", "https://", "https://example.com/a b")) {
            assertThrows(LinkException.class, () -> service.create(null, url, null), url);
        }
        assertTrue(store.state.links().isEmpty());
        assertTrue(store.state.owners().isEmpty());
    }

    @Test
    void opensFullShortLinkAndBareCodeWithoutChangingTarget() throws IOException {
        Creation link = create(null, 3);
        List<URI> opened = new ArrayList<>();

        Visit first = service.open(reference(link), opened::add);
        Visit second = service.open(link.link().code(), opened::add);

        assertEquals(List.of(URI.create(TARGET), URI.create(TARGET)), opened);
        assertEquals(1, first.link().visits());
        assertEquals(2, second.link().visits());
        assertFalse(second.exhausted());
    }

    @Test
    void rejectsForeignShortLinkEvenWithKnownCode() throws IOException {
        Creation link = create(null, 1);
        String foreignReference = "https://example.net/l/" + link.link().code();

        assertThrows(LinkException.class, () -> service.open(foreignReference, uri -> fail("Opened foreign link")));
        assertEquals(List.of(link.link()), service.list(link.owner()));
    }

    @Test
    void lastVisitSucceedsAndFurtherVisitsAreBlocked() throws IOException {
        Creation link = create(null, 1);
        List<URI> opened = new ArrayList<>();

        Visit last = service.open(reference(link), opened::add);
        assertThrows(LinkException.class, () -> service.open(reference(link), opened::add));

        assertTrue(last.exhausted());
        assertEquals(1, last.link().visits());
        assertEquals(List.of(URI.create(TARGET)), opened);
    }

    @Test
    void sendsLimitNoticeOnceAndOnlyToOwner() throws IOException {
        Creation alice = create(null, 1);
        Creation bob = create(null, 1);

        service.open(reference(alice), uri -> { });
        assertThrows(LinkException.class, () -> service.open(reference(alice), uri -> fail("Opened blocked link")));

        Notice notice = new Notice(alice.link().code(), Notice.Reason.LIMIT_REACHED, clock.instant());
        assertEquals(List.of(notice), service.notifications(alice.owner()));
        assertTrue(service.notifications(bob.owner()).isEmpty());
    }

    @Test
    void removesExpiredTargetAtBoundaryAndKeepsOneNotice() throws IOException {
        Creation link = create(null, 2);
        clock.advance(TTL.minusNanos(1));
        service.purgeExpired();
        assertEquals(List.of(link.link()), service.list(link.owner()));

        clock.advance(Duration.ofNanos(1));
        service.purgeExpired();
        service.purgeExpired();
        assertTrue(service.list(link.owner()).isEmpty());
        assertFalse(store.state.links().containsKey(link.link().code()));
        assertThrows(LinkException.class, () -> service.open(reference(link), uri -> fail("Opened expired link")));

        Notice notice = new Notice(link.link().code(), Notice.Reason.EXPIRED, clock.instant());
        assertEquals(List.of(notice), service.notifications(link.owner()));
        assertNotEquals(link.link().code(), create(link.owner(), 2).link().code());
    }

    @Test
    void openingAnExpiredLinkDoesNotDependOnCleanupSchedule() throws IOException {
        Creation link = create(null, 5);
        clock.advance(TTL);

        assertThrows(LinkException.class, () -> service.open(reference(link), uri -> fail("Opened expired link")));
        assertTrue(store.state.links().isEmpty());
    }

    @Test
    void ownerCanEditTargetAndLimitWithoutResettingVisitsOrTtl() throws IOException {
        Creation link = create(null, 3);
        service.open(reference(link), uri -> { });
        clock.advance(Duration.ofMinutes(1));

        Link edited = service.edit(link.owner(), reference(link), 2, NEW_TARGET);

        assertEquals(link.link().code(), edited.code());
        assertEquals(link.link().expiresAt(), edited.expiresAt());
        assertEquals(1, edited.visits());
        assertEquals(2, edited.limit());
        assertTrue(service.open(reference(link), uri -> assertEquals(URI.create(NEW_TARGET), uri)).exhausted());
    }

    @Test
    void rejectsInvalidEditWithoutPersistingPartialChanges() throws IOException {
        Creation link = create(null, 3);
        Link visited = service.open(reference(link), uri -> { }).link();

        assertThrows(LinkException.class, () -> service.edit(link.owner(), reference(link), 1, NEW_TARGET));
        assertThrows(LinkException.class, () -> service.edit(link.owner(), reference(link), 4, "broken"));

        assertEquals(List.of(visited), service.list(link.owner()));
    }

    @Test
    void ownerCanRaiseAnExhaustedLimit() throws IOException {
        Creation link = create(null, 1);
        service.open(reference(link), uri -> { });

        Link edited = service.edit(link.owner(), reference(link), 2, null);
        Visit visit = service.open(reference(link), uri -> assertEquals(URI.create(TARGET), uri));

        assertEquals(1, edited.visits());
        assertEquals(2, visit.link().visits());
        assertTrue(visit.exhausted());
    }

    @Test
    void onlyOwnerCanEditOrDeleteLink() throws IOException {
        Creation alice = create(null, 1);
        Creation bob = create(null, 1);

        assertThrows(LinkException.class, () -> service.edit(bob.owner(), reference(alice), 2, NEW_TARGET));
        assertThrows(LinkException.class, () -> service.delete(bob.owner(), reference(alice)));
        assertEquals(List.of(alice.link()), service.list(alice.owner()));
        service.delete(alice.owner(), reference(alice));

        assertTrue(service.list(alice.owner()).isEmpty());
        assertThrows(LinkException.class, () -> service.open(reference(alice), uri -> fail("Opened deleted link")));
        assertEquals(List.of(bob.link()), service.list(bob.owner()));
    }

    @Test
    void browserFailureDoesNotConsumeVisitOrNotifyOwner() throws IOException {
        Creation link = create(null, 1);

        assertThrows(IOException.class, () -> service.open(reference(link), uri -> {
            throw new IOException("Browser launch failed");
        }));

        assertEquals(List.of(link.link()), service.list(link.owner()));
        assertTrue(service.notifications(link.owner()).isEmpty());
        assertTrue(service.open(reference(link), uri -> { }).exhausted());
    }

    @Test
    void storageFailurePreventsUncountedRedirect() throws IOException {
        Creation link = create(null, 1);
        store.failNextWrite = true;

        assertThrows(IOException.class, () -> service.open(reference(link), uri -> fail("Opened unsaved visit")));

        assertEquals(List.of(link.link()), service.list(link.owner()));
        assertTrue(service.notifications(link.owner()).isEmpty());
        assertTrue(service.open(reference(link), uri -> { }).exhausted());
    }

    @Test
    void concurrentOpensNeverExceedLimit() throws Exception {
        Creation link = create(null, 4);
        AtomicInteger browserLaunches = new AtomicInteger();
        List<Callable<Boolean>> attempts = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            attempts.add(() -> {
                try {
                    service.open(reference(link), uri -> browserLaunches.incrementAndGet());
                    return true;
                } catch (LinkException blocked) {
                    return false;
                }
            });
        }

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            int accepted = 0;
            for (Future<Boolean> result : pool.invokeAll(attempts)) {
                if (result.get()) {
                    accepted++;
                }
            }
            assertEquals(4, accepted);
            assertEquals(4, browserLaunches.get());
        } finally {
            pool.shutdownNow();
        }
    }

    private Creation create(UUID owner, Integer limit) throws IOException {
        return service.create(owner, TARGET, limit);
    }

    private String reference(Creation link) {
        return service.shortUrl(link.link().code());
    }

    private static final class MemoryStore implements LinkStore {
        private State state = State.empty();
        private boolean failNextWrite;

        @Override
        public State load() {
            return state;
        }

        @Override
        public void save(State nextState) throws IOException {
            if (failNextWrite) {
                failNextWrite = false;
                throw new IOException("Could not save state");
            }
            state = nextState;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-11-30T10:00:00Z");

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
