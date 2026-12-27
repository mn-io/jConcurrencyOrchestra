package net.mnio.jConcurrencyOrchestra.test;

import net.mnio.jConcurrencyOrchestra.InterruptService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Runs tasks in a given order, only one at a time. A task hands over whenever it calls {@link #interrupt(String)} or ends.
 */
public class OrchestratedInterruptServiceImpl implements InterruptService {

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final Duration timeout;

    private volatile Collection<TaskWrapper> tasks;

    private volatile OrchestrationException misuse;

    /**
     * Uses a timeout of 30 seconds.
     */
    public OrchestratedInterruptServiceImpl() {
        this(Duration.ofSeconds(30));
    }

    /**
     * @param timeout how long a task may run until it has to interrupt or end
     */
    public OrchestratedInterruptServiceImpl(final Duration timeout) {
        this.timeout = timeout;
    }

    /**
     * Executes all tasks in given order.
     * If last task is executed and interruptions are still called, it will ignore and continue with finishing them in same running order given.
     * e.g. task1, then task2, and so on.
     *
     * @param runningOrder
     * @return true if all tasks ran successfully
     * @throws InterruptedException
     * @throws OrchestrationException if another thread than a task interrupts, if a task has already ended when it is its turn or if a task neither interrupts nor ends in time, e.g. as it needs a lock of a paused task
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
        final Map<Task, TaskWrapper> wrappers = new IdentityHashMap<>();
        final Collection<TaskWrapper> all = new LinkedHashSet<>();
        for (final Step step : runningOrder) {
            all.add(wrappers.computeIfAbsent(step.getTask(), OrchestratedInterruptServiceImpl::wrap));
        }
        log.info("Running order: {}", Stream.of(runningOrder).map(step -> wrappers.get(step.getTask()) + step.toString()).collect(Collectors.joining(", ")));

        final Semaphore handedOver = new Semaphore(0);
        misuse = null;
        tasks = all;
        try {
            for (final TaskWrapper task : all) {
                task.start(handedOver);
            }

            for (final Step step : runningOrder) {
                final TaskWrapper task = wrappers.get(step.getTask());
                do {
                    proceed(task, step, handedOver);
                } while (!step.isDone(task));
            }

            for (final TaskWrapper task : all) {
                while (!task.isFinished()) {
                    proceed(task, Step.finish(task), handedOver);
                }
            }
        } finally {
            tasks = null;
            all.forEach(TaskWrapper::abort);
        }

        if (misuse != null) {
            throw misuse;
        }
        return all.stream().allMatch(TaskWrapper::isSuccess);
    }

    private void proceed(final TaskWrapper task, final Step step, final Semaphore handedOver) throws InterruptedException {
        if (task.isFinished()) {
            throw new OrchestrationException(task + " has already ended, cannot run it" + (step.toString().isEmpty() ? " again" : step), task.getFailure());
        }
        task.proceed();
        if (!handedOver.tryAcquire(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            final String stack = Stream.of(task.getStackTrace()).map(e -> "\n\tat " + e).collect(Collectors.joining());
            throw new OrchestrationException(task + " did neither interrupt nor end within " + timeout + ", it is blocked or too slow:" + stack);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void interrupt(final String description) {
        final Collection<TaskWrapper> running = tasks;
        if (running == null) {
            throw new IllegalStateException("Cannot execute without start() call first.");
        }

        if (!(Thread.currentThread() instanceof TaskWrapper task) || !running.contains(task)) {
            // kept for start() as the exception might get lost in the other thread
            misuse = new OrchestrationException("Interruption called by " + Thread.currentThread() + " which is not a task, e.g. as a task started it");
            throw misuse;
        }

        final String suffix = description == null ? "" : " '" + description + "'";
        final int count = task.countInterruption();
        log.info("{}. time for thread - Interruption{} called", count, suffix);
        task.pause(description);
        log.info("{}. time for thread - Continue from interruption{}", count, suffix);
    }

    private static TaskWrapper wrap(final Task task) {
        if (task instanceof TaskWrapper wrapper) {
            return wrapper;
        }
        return new TaskWrapper() {
            @Override
            public void toBeCalled() throws Throwable {
                task.toBeCalled();
            }
        };
    }
}
