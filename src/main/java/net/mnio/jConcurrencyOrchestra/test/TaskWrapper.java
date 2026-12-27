package net.mnio.jConcurrencyOrchestra.test;

import java.util.UUID;
import java.util.function.Predicate;

/**
 * Wrapper to be extended for running arbitrary code within {@link OrchestratedInterruptServiceImpl} in its own thread.
 * Only needed to name a task or to verify its exceptions, otherwise a simple {@link Task} is sufficient.
 */
public abstract class TaskWrapper extends Thread implements Task {

    private volatile TaskRunner runner;

    /**
     * Creates thread with given name as suffix
     *
     * @param name
     */
    public TaskWrapper(final String name) {
        setName(getName() + "-Task-" + name);
    }

    /**
     * Creates thread with random name as suffix
     */
    public TaskWrapper() {
        this(UUID.randomUUID().toString().split("-")[0]);
    }

    void setRunner(final TaskRunner runner) {
        this.runner = runner;
    }

    /**
     * Waits for its first turn to execute {@link #toBeCalled()}.
     */
    @Override
    public void run() {
        if (runner == null) {
            throw new IllegalStateException("Has to be started by OrchestratedInterruptServiceImpl.");
        }
        runner.run();
    }

    /**
     * True if message is found in any exception message thrown.
     * It will search recursively within stack trace.
     *
     * @param messageContains
     * @return
     */
    public boolean hasExceptionMessage(final String messageContains) {
        return hasException(e -> e.getMessage() != null && e.getMessage().contains(messageContains));
    }

    /**
     * True if exception type is matching any exception thrown.
     * It will search recursively within stack trace.
     *
     * @param typeLookingFor
     * @return
     */
    public boolean hasExceptionType(final Class<? extends Throwable> typeLookingFor) {
        return hasException(e -> e.getClass().equals(typeLookingFor));
    }

    private boolean hasException(final Predicate<Throwable> condition) {
        Throwable e = runner == null ? null : runner.getFailure();
        while (e != null) {
            if (condition.test(e)) {
                return true;
            }
            e = e.getCause();
        }
        return false;
    }

    /**
     * True if no exception occurred.
     *
     * @return
     */
    public boolean isSuccess() {
        return runner != null && runner.isSuccess();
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
}
