package net.mnio.jConcurrencyOrchestra.test;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests how the running order is processed.
 */
public class OrchestrationTest {

    private final List<String> events = new ArrayList<>();

    @Test
    public void handsOverWithoutDelay() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final Task task = () -> {
            for (int i = 0; i < 100; i++) {
                service.interrupt();
            }
        };

        assertTimeout(Duration.ofSeconds(2), () -> assertTrue(service.start(task)));
    }

    @Test
    public void failsIfTaskNeedsLockOfPausedTask() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl(Duration.ofMillis(200));
        final Object lock = new Object();
        final TaskWrapper holdsLock = task("holds-lock", () -> {
            synchronized (lock) {
                service.interrupt();
                events.add("must not continue after abort");
            }
        });
        final TaskWrapper needsLock = task("needs-lock", () -> {
            synchronized (lock) {
                events.add("got lock");
            }
        });

        final OrchestrationException e = assertThrows(OrchestrationException.class, () -> service.start(holdsLock, needsLock, holdsLock));

        assertTrue(e.getMessage().contains("needs-lock"), e.getMessage());
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            holdsLock.join();
            needsLock.join();
        });
        assertEquals(List.of("got lock"), events);
    }

    @Test
    public void failsIfTaskEndsBeforeRunningOrder() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final Task ends = () -> events.add("ends");

        assertThrows(OrchestrationException.class, () -> service.start(ends, ends));
    }

    @Test
    public void reportsWhyTaskEndedTooEarly() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final IllegalStateException failure = new IllegalStateException("expected");
        final Task fails = () -> {
            throw failure;
        };

        final OrchestrationException e = assertThrows(OrchestrationException.class, () -> service.start(fails, fails));
        assertSame(failure, e.getCause());
    }

    @Test
    public void failsIfChildThreadInterrupts() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final Task swallowsException = () -> CompletableFuture.runAsync(service::interrupt).exceptionally(e -> null).join();

        final OrchestrationException e = assertThrows(OrchestrationException.class, () -> service.start(swallowsException));
        assertTrue(e.getMessage().contains("not a task"), e.getMessage());
    }

    private static TaskWrapper task(final String name, final Task task) {
        return new TaskWrapper(name) {
            @Override
            public void toBeCalled() throws Throwable {
                task.toBeCalled();
            }
        };
    }
}
