package net.mnio.jConcurrencyOrchestra.test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;


/**
 * Wrapper to be extended for running arbitrary code within {@link OrchestratedInterruptServiceImpl} in its own thread.
 */
public abstract class TaskWrapper extends Thread implements Task {

    private List<String> exceptionMessages = new ArrayList<>();

    private List<Class<? extends Throwable>> exceptionTypes = new ArrayList<>();

    private final Semaphore turn = new Semaphore(0);

    private Semaphore handedOver;

    private int interruptions;

    private volatile String checkpoint;

    private volatile boolean success;

    private volatile Throwable failure;

    private volatile boolean finished;

    private volatile boolean aborted;

    /**
     * Creates thread with given name as suffix
     *
     * @param name
     */
    public TaskWrapper(final String name) {
        setName(getName() + "-Task-" + name);
        setDaemon(true); // a blocked task must not keep the JVM alive
    }


    /**
     * Creates thread with random name as suffix
     */
    public TaskWrapper() {
        this(UUID.randomUUID().toString().split("-")[0]);
    }

    /**
     * Waits for its first turn to execute {@link #toBeCalled()}.
     * Records status and exceptions.
     */
    @Override
    public void run() {
        turn.acquireUninterruptibly();
        if (aborted) {
            return;
        }

        try {
            toBeCalled();
            success = true;
        } catch (final Throwable e) {
            failure = e;
            collectExceptionDataRecursively(e);
            if (!aborted) {
                e.printStackTrace();
            }
        } finally {
            finished = true;
            handedOver.release();
        }
    }

    /**
     * True if message is found in any exception message thrown.
     * It will search recursively within stack trace.
     *
     * @param messageContains
     * @return
     */
    public boolean hasExceptionMessage(final String messageContains) {
        for (final String exceptionMessage : exceptionMessages) {
            if (exceptionMessage != null && exceptionMessage.contains(messageContains)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if exception type is matching any exception thrown.
     * It will search recursively within stack trace.
     *
     * @param typeLookingFor
     * @return
     */
    public boolean hasExceptionType(final Class<? extends Throwable> typeLookingFor) {
        for (final Class<? extends Throwable> exceptionType : exceptionTypes) {
            if (exceptionType.equals(typeLookingFor)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if no exception occurred.
     *
     * @return
     */
    public boolean isSuccess() {
        return success;
    }

    @Override
    public String toString() {
        return getName();
    }

    /**
     * {@inheritDoc}
     *
     * @throws Throwable
     */
    public abstract void toBeCalled() throws Throwable;

    /**
     * @param handedOver released each time this task pauses or ends
     */
    void start(final Semaphore handedOver) {
        this.handedOver = handedOver;
        start();
    }

    void proceed() {
        turn.release();
    }

    void pause(final String checkpoint) {
        this.checkpoint = checkpoint;
        handedOver.release();
        turn.acquireUninterruptibly();
        if (aborted) {
            throw new OrchestrationException(this + " was aborted");
        }
    }

    /**
     * Ends this task if it is still running or paused.
     */
    void abort() {
        if (finished) {
            return;
        }
        aborted = true;
        turn.release();
        interrupt();
    }

    int countInterruption() {
        return ++interruptions;
    }

    Throwable getFailure() {
        return failure;
    }

    /**
     * @return description of the last interruption
     */
    String getCheckpoint() {
        return checkpoint;
    }

    boolean isFinished() {
        return finished;
    }

    private void collectExceptionDataRecursively(Throwable t) {
        while (t != null) {
            exceptionMessages.add(t.getMessage());
            exceptionTypes.add(t.getClass());
            t = t.getCause();
        }
    }
}
