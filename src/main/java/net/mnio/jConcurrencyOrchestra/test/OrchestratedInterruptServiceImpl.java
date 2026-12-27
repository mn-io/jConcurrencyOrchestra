package net.mnio.jConcurrencyOrchestra.test;

import net.mnio.jConcurrencyOrchestra.InterruptService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Runs tasks in a given order, only one at a time. A task hands over whenever it calls {@link #interrupt(String)} or ends.
 */
public class OrchestratedInterruptServiceImpl implements InterruptService {

    private final Logger log = LoggerFactory.getLogger(getClass());

    private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(1);

    private final Duration timeout;

    private final ThreadFactory threadFactory;

    private volatile Collection<TaskRunner> runners;

    private volatile OrchestrationException misuse;

    /**
     * Uses a timeout of 30 seconds.
     */
    public OrchestratedInterruptServiceImpl() {
        this(Duration.ofSeconds(30));
    }

    /**
     * @param timeout how long a task may run for each step, including all interruptions it passes
     */
    public OrchestratedInterruptServiceImpl(final Duration timeout) {
        this(timeout, Executors.defaultThreadFactory());
    }

    /**
     * @param timeout       how long a task may run for each step, including all interruptions it passes
     * @param threadFactory creates the thread of each task, e.g. {@code Thread.ofVirtual().factory()}.
     *                      Not used for a {@link TaskWrapper}, which is a thread itself.
     */
    public OrchestratedInterruptServiceImpl(final Duration timeout, final ThreadFactory threadFactory) {
        this.timeout = timeout;
        this.threadFactory = threadFactory;
    }

    /**
     * Executes all tasks in given order.
     * If last task is executed and interruptions are still called, it will ignore and continue with finishing them in same running order given.
     * e.g. task1, then task2, and so on.
     *
     * @param runningOrder
     * @return true if all tasks ran successfully
     * @throws InterruptedException
     * @throws OrchestrationException if another thread than a task interrupts, if a task has already ended when it is its turn or if a task does not complete its step in time, e.g. as it needs a lock of a paused task
     */
    public boolean start(final Task... runningOrder) throws InterruptedException {
        return start(Stream.of(runningOrder).map(Step::next).toArray(Step[]::new));
    }

    /**
     * Same as {@link #start(Task...)}, but each step defines how far its task runs, e.g.
     * <pre>
     * start(until(task1, "before-save"), finish(task2), finish(task1))
     * </pre>
     *
     * @param runningOrder
     * @return true if all tasks ran successfully
     * @throws InterruptedException
     * @throws OrchestrationException see {@link #start(Task...)}, also if a task ends without reaching its checkpoint
     */
    public boolean start(final Step... runningOrder) throws InterruptedException {
        return run(runningOrder).stream().allMatch(TaskRunner::isSuccess);
    }

    /**
     * Same as {@link #start(Task...)}, but does not hide why a task failed.
     *
     * @param runningOrder
     * @throws InterruptedException
     * @throws OrchestrationException see {@link #start(Task...)}, also if a task throws an exception, which is the cause then
     */
    public void startOrFail(final Task... runningOrder) throws InterruptedException {
        startOrFail(Stream.of(runningOrder).map(Step::next).toArray(Step[]::new));
    }

    /**
     * Same as {@link #start(Step...)}, but does not hide why a task failed.
     *
     * @param runningOrder
     * @throws InterruptedException
     * @throws OrchestrationException see {@link #start(Step...)}, also if a task throws an exception, which is the cause then
     */
    public void startOrFail(final Step... runningOrder) throws InterruptedException {
        OrchestrationException exception = null;
        for (final TaskRunner runner : run(runningOrder)) {
            if (runner.isSuccess()) {
                continue;
            }
            final OrchestrationException failed = new OrchestrationException(runner + " failed", runner.getFailure());
            if (exception == null) {
                exception = failed;
            } else {
                exception.addSuppressed(failed);
            }
        }
        if (exception != null) {
            throw exception;
        }
    }

    private Collection<TaskRunner> run(final Step... runningOrder) throws InterruptedException {
        if (runners != null) {
            throw new OrchestrationException("Already started, wait until it is done or use another instance");
        }

        final Map<Task, TaskRunner> runnerByTask = new IdentityHashMap<>();
        final Collection<TaskRunner> all = new LinkedHashSet<>();
        for (final Step step : runningOrder) {
            all.add(runnerByTask.computeIfAbsent(step.getTask(), task -> new TaskRunner(task, "Task-" + (all.size() + 1), threadFactory)));
        }
        log.info("Running order: {}", Stream.of(runningOrder).map(step -> runnerByTask.get(step.getTask()) + step.toString()).collect(Collectors.joining(", ")));

        misuse = null;
        runners = all;
        try {
            all.forEach(TaskRunner::start);

            for (final Step step : runningOrder) {
                execute(step, runnerByTask.get(step.getTask()));
            }

            for (final TaskRunner runner : all) {
                if (!runner.isFinished()) {
                    execute(Step.finish(runner.getTask()), runner);
                }
            }
        } catch (final OrchestrationException e) {
            if (misuse != null) {
                e.addSuppressed(misuse); // probably the reason
            }
            throw e;
        } finally {
            runners = null;
            abort(all);
        }

        if (misuse != null) {
            throw misuse;
        }
        return all;
    }

    private void execute(final Step step, final TaskRunner runner) throws InterruptedException {
        if (step.getBlockedAfter().isPresent()) {
            executeUntilBlocked(step, runner);
            return;
        }

        final long deadline = System.nanoTime() + timeout.toNanos();
        do {
            proceed(step, runner);
            if (!runner.awaitHandover(deadline - System.nanoTime())) {
                throw new OrchestrationException(runner + " did not complete its step" + step + " within " + timeout + ", it is blocked, too slow or interrupts endlessly:" + stackTrace(runner));
            }
        } while (!step.isDone(runner));
    }

    private void executeUntilBlocked(final Step step, final TaskRunner runner) throws InterruptedException {
        proceed(step, runner);
        if (runner.awaitHandover(step.getBlockedAfter().orElseThrow().toNanos())) {
            final String reached = runner.isFinished() ? "ended" : "reached interruption '" + runner.getCheckpoint() + "'";
            throw new OrchestrationException(runner + " was expected to be blocked but has " + reached, runner.getFailure());
        }
    }

    private void proceed(final Step step, final TaskRunner runner) {
        if (runner.isRunning()) {
            return; // was blocked before
        }
        if (runner.isFinished()) {
            throw new OrchestrationException(runner + " has already ended, cannot run it" + (step.toString().isEmpty() ? " again" : step), runner.getFailure());
        }
        runner.proceed();
    }

    /**
     * Paused tasks clean up one after another, so that they do not disturb each other or whatever follows after start().
     */
    private void abort(final Collection<TaskRunner> all) {
        final List<TaskRunner> unfinished = all.stream().filter(runner -> !runner.isFinished()).toList();
        unfinished.forEach(TaskRunner::checkHandover);
        unfinished.stream().filter(TaskRunner::isRunning).forEach(TaskRunner::abort);
        for (final TaskRunner runner : unfinished) {
            if (!runner.isRunning()) {
                runner.abort();
                runner.join(CLEANUP_TIMEOUT);
            }
        }
        unfinished.forEach(runner -> runner.join(CLEANUP_TIMEOUT));
    }

    private static String stackTrace(final TaskRunner runner) {
        return Stream.of(runner.getThread().getStackTrace()).map(e -> "\n\tat " + e).collect(Collectors.joining());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void interrupt(final String description) {
        final Collection<TaskRunner> running = runners;
        if (running == null) {
            throw new IllegalStateException("Cannot execute without start() call first.");
        }

        for (final TaskRunner runner : running) {
            if (runner.getThread() == Thread.currentThread()) {
                runner.pause(description);
                return;
            }
        }

        // kept for start() as the exception might get lost in the other thread
        misuse = new OrchestrationException("Interruption called by " + Thread.currentThread() + " which is not a task, e.g. as a task started it");
        throw misuse;
    }
}
