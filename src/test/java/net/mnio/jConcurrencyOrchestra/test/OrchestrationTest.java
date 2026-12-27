package net.mnio.jConcurrencyOrchestra.test;

import net.mnio.jConcurrencyOrchestra.InterruptService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.locks.ReentrantLock;

import static net.mnio.jConcurrencyOrchestra.test.Step.finish;
import static net.mnio.jConcurrencyOrchestra.test.Step.until;
import static net.mnio.jConcurrencyOrchestra.test.Step.untilBlocked;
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

    @Test
    public void runsUntilNamedCheckpoints() throws Exception {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final Task task1 = loadAndSave("1", service);
        final Task task2 = loadAndSave("2", service);

        assertTrue(service.start(until(task1, "before-save"), finish(task2), finish(task1)));

        assertEquals(List.of("load 1", "load 2", "save 2", "save 1"), events);
    }

    @Test
    public void failsIfCheckpointIsNotReached() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();

        final OrchestrationException e = assertThrows(OrchestrationException.class,
                () -> service.start(until(loadAndSave("1", service), "unknown")));
        assertTrue(e.getMessage().contains("until 'unknown'"), e.getMessage());
    }

    private Task loadAndSave(final String name, final InterruptService service) {
        return () -> {
            service.interrupt("before-load");
            events.add("load " + name);
            service.interrupt("before-save");
            events.add("save " + name);
        };
    }

    @Test
    @EnabledForJreRange(min = JRE.JAVA_21)
    public void runsTasksInVirtualThreads() throws Exception {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl(Duration.ofSeconds(5), virtualThreadFactory());
        final Task task1 = () -> {
            events.add("1 virtual: " + isVirtual());
            service.interrupt("checkpoint");
            events.add("1 end");
        };
        final Task task2 = () -> events.add("2 virtual: " + isVirtual());

        assertTrue(service.start(until(task1, "checkpoint"), finish(task2), finish(task1)));
        assertEquals(List.of("1 virtual: true", "2 virtual: true", "1 end"), events);
    }

    /**
     * Reflection is needed as long as Java 17 is supported.
     */
    private static ThreadFactory virtualThreadFactory() throws ReflectiveOperationException {
        final Object builder = Thread.class.getMethod("ofVirtual").invoke(null);
        return (ThreadFactory) Class.forName("java.lang.Thread$Builder").getMethod("factory").invoke(builder);
    }

    private static boolean isVirtual() throws ReflectiveOperationException {
        return (boolean) Thread.class.getMethod("isVirtual").invoke(Thread.currentThread());
    }

    @Test
    public void failsIfTaskInterruptsEndlessly() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl(Duration.ofMillis(200));
        final Task retriesForever = () -> {
            while (true) {
                service.interrupt("retry");
            }
        };

        assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                assertThrows(OrchestrationException.class, () -> service.start(finish(retriesForever))));
    }

    @Test
    public void pausedTasksCleanUpBeforeStartReturns() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final Task task1 = cleansUp("1", service);
        final Task task2 = cleansUp("2", service);
        final Task ends = () -> {
        };

        assertThrows(OrchestrationException.class, () -> service.start(task1, task2, ends, ends));
        assertEquals(List.of("1 begin", "1 end, interrupted: false", "2 begin", "2 end, interrupted: false"), events);
    }

    private Task cleansUp(final String name, final InterruptService service) {
        return () -> {
            try {
                service.interrupt();
            } finally {
                events.add(name + " begin");
                final boolean interrupted = Thread.currentThread().isInterrupted();
                Thread.sleep(50); // cleaning up takes some time
                events.add(name + " end, interrupted: " + interrupted);
            }
        };
    }

    @Test
    public void reportsChildThreadIfCheckpointIsNotReached() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final Task task = () -> CompletableFuture.runAsync(() -> service.interrupt("checkpoint")).exceptionally(e -> null).join();

        final OrchestrationException e = assertThrows(OrchestrationException.class, () -> service.start(until(task, "checkpoint")));
        assertTrue(e.getMessage().contains("until 'checkpoint'"), e.getMessage());
        assertTrue(e.getSuppressed()[0].getMessage().contains("not a task"), e.getSuppressed()[0].getMessage());
    }

    @Test
    public void startOrFailReportsAllFailures() throws Exception {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final AssertionError failure1 = new AssertionError("1");
        final AssertionError failure2 = new AssertionError("2");
        final Task fails1 = () -> {
            throw failure1;
        };
        final Task fails2 = () -> {
            throw failure2;
        };

        service.startOrFail(finish(() -> events.add("works")));
        final OrchestrationException e = assertThrows(OrchestrationException.class, () -> service.startOrFail(fails1, fails2));

        assertSame(failure1, e.getCause());
        assertSame(failure2, e.getSuppressed()[0].getCause());
    }

    @Test
    public void taskWrapperCanOnlyBeStartedOnce() throws Exception {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final TaskWrapper task = task("once", () -> events.add("once"));

        assertTrue(service.start(task));
        final OrchestrationException e = assertThrows(OrchestrationException.class, () -> service.start(task));
        assertTrue(e.getMessage().contains("already started"), e.getMessage());
    }

    @Test
    public void cannotBeStartedByItsOwnTask() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final Task nested = () -> service.start(() -> events.add("never"));

        final OrchestrationException e = assertThrows(OrchestrationException.class, () -> service.startOrFail(nested));
        assertTrue(e.getCause().getMessage().contains("Already started"), e.getCause().getMessage());
        assertTrue(events.isEmpty());
    }

    @Test
    public void taskWaitsForLockOfPausedTask() throws Exception {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final ReentrantLock lock = new ReentrantLock();
        final Task task1 = withLock("1", lock, service);
        final Task task2 = withLock("2", lock, service);

        service.startOrFail(until(task1, "locked"), untilBlocked(task2), finish(task1), until(task2, "locked"), finish(task2));
        assertEquals(List.of("1 locked", "1 unlocks", "2 locked", "2 unlocks"), events);
    }

    @Test
    public void blockedTaskMayEndBeforeItsNextStep() throws Exception {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();
        final CompletableFuture<Void> isReady = new CompletableFuture<>();
        final CompletableFuture<Void> hasContinued = new CompletableFuture<>();
        final Task waits = () -> {
            isReady.join();
            hasContinued.complete(null);
        };
        final Task completes = () -> {
            isReady.complete(null);
            hasContinued.join();
        };

        service.startOrFail(untilBlocked(waits), finish(completes), finish(waits));
    }

    @Test
    public void failsIfTaskIsNotBlocked() {
        final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl();

        final OrchestrationException ended = assertThrows(OrchestrationException.class,
                () -> service.start(untilBlocked(() -> events.add("not blocked"))));
        assertTrue(ended.getMessage().contains("has ended"), ended.getMessage());

        final OrchestrationException paused = assertThrows(OrchestrationException.class,
                () -> service.start(untilBlocked(() -> service.interrupt("checkpoint"))));
        assertTrue(paused.getMessage().contains("'checkpoint'"), paused.getMessage());
    }

    private Task withLock(final String name, final ReentrantLock lock, final InterruptService service) {
        return () -> {
            lock.lock();
            try {
                events.add(name + " locked");
                service.interrupt("locked");
                events.add(name + " unlocks");
            } finally {
                lock.unlock();
            }
        };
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
