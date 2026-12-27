package net.mnio.jConcurrencyOrchestra.test;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Executes a task in its own thread, but only when it is its turn.
 */
class TaskRunner implements Runnable {

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final Task task;

    private final Thread thread;

    /**
     * Released to let the task continue.
     */
    private final Semaphore turn = new Semaphore(0);

    /**
     * Released each time the task pauses or ends.
     */
    private final Semaphore handedOver = new Semaphore(0);

    /**
     * Only used by the orchestrating thread.
     */
    private boolean running;

    private int interruptions;

    private volatile String checkpoint;

    private volatile Throwable failure;

    private volatile boolean finished;

    private volatile boolean aborted;

    TaskRunner(final Task task, final String name, final ThreadFactory threadFactory) {
        this.task = task;
        if (task instanceof TaskWrapper wrapper) {
            if (wrapper.getState() != Thread.State.NEW) {
                throw new OrchestrationException(wrapper + " was already started, create a new one for each start");
            }
            wrapper.setRunner(this);
            thread = wrapper;
        } else {
            thread = threadFactory.newThread(this);
            thread.setName(name);
        }
        thread.setDaemon(true); // a blocked task must not keep the JVM alive
    }

    @Override
    public void run() {
        turn.acquireUninterruptibly();
        try {
            if (!aborted) {
                task.toBeCalled();
            }
        } catch (final Throwable e) {
            failure = e;
            if (!aborted) {
                log.error("{} failed", this, e);
            }
        } finally {
            finished = true;
            handedOver.release();
        }
    }

    void start() {
        thread.start();
    }

    void proceed() {
        running = true;
        turn.release();
    }

    /**
     * @return true if the task has paused or ended in time
     */
    boolean awaitHandover(final long nanos) throws InterruptedException {
        if (handedOver.tryAcquire(nanos, TimeUnit.NANOSECONDS)) {
            running = false;
        }
        return !running;
    }

    /**
     * A task which was blocked might have paused in the meantime.
     */
    void checkHandover() {
        if (handedOver.tryAcquire()) {
            running = false;
        }
    }

    /**
     * @return true if it is the turn of the task and it has not handed over yet
     */
    boolean isRunning() {
        return running;
    }

    /**
     * Called by the task itself.
     */
    void pause(final String checkpoint) {
        this.checkpoint = checkpoint;
        final String suffix = checkpoint == null ? "" : " '" + checkpoint + "'";
        final int count = ++interruptions;
        log.info("{}. time for thread - Interruption{} called", count, suffix);
        handedOver.release();
        turn.acquireUninterruptibly();
        if (aborted) {
            throw new OrchestrationException(this + " was aborted");
        }
        log.info("{}. time for thread - Continue from interruption{}", count, suffix);
    }

    /**
     * Ends the task. Its thread is only interrupted if it does not wait for its turn, otherwise its clean up, e.g. a rollback, could fail.
     */
    void abort() {
        aborted = true;
        if (running) {
            thread.interrupt();
        }
        turn.release();
    }

    void join(final Duration timeout) {
        try {
            thread.join(timeout.toMillis());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    Task getTask() {
        return task;
    }

    Thread getThread() {
        return thread;
    }

    /**
     * @return description of the last interruption
     */
    String getCheckpoint() {
        return checkpoint;
    }

    Throwable getFailure() {
        return failure;
    }

    boolean isFinished() {
        return finished;
    }

    boolean isSuccess() {
        return finished && !aborted && failure == null;
    }

    @Override
    public String toString() {
        return thread.getName();
    }
}
