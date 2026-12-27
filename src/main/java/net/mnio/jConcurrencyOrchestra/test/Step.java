package net.mnio.jConcurrencyOrchestra.test;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * Part of a running order: runs a task until it reaches a certain point.
 */
public final class Step {

    private final Task task;

    private final Mode mode;

    private final String checkpoint;

    /**
     * Only for {@link Mode#BLOCKED}
     */
    private final Duration blockedAfter;

    private enum Mode {NEXT, CHECKPOINT, BLOCKED, END}

    private Step(final Task task, final Mode mode, final String checkpoint) {
        this(task, mode, checkpoint, null);
    }

    private Step(final Task task, final Mode mode, final String checkpoint, final Duration blockedAfter) {
        this.blockedAfter = blockedAfter;
        this.task = Objects.requireNonNull(task);
        this.mode = mode;
        this.checkpoint = checkpoint;
    }

    /**
     * Runs until the next interruption, whichever it is, or until the end.
     */
    public static Step next(final Task task) {
        return new Step(task, Mode.NEXT, null);
    }

    /**
     * Runs until the interruption with given description, others are passed.
     */
    public static Step until(final Task task, final String checkpoint) {
        return new Step(task, Mode.CHECKPOINT, Objects.requireNonNull(checkpoint));
    }

    /**
     * Runs until the end, all interruptions are passed.
     */
    public static Step finish(final Task task) {
        return new Step(task, Mode.END, null);
    }

    /**
     * Same as {@link #untilBlocked(Task, Duration)} with 200 milliseconds.
     */
    public static Step untilBlocked(final Task task) {
        return untilBlocked(task, Duration.ofMillis(200));
    }

    /**
     * Runs until it has to wait for another task, e.g. for a lock. It continues on its own as soon as it can, therefore it
     * might run at the same time as the task it has waited for. Add another step to wait for it, e.g.
     * <pre>
     * until(task1, "locked"), untilBlocked(task2), finish(task1), finish(task2)
     * </pre>
     * There is no general way to detect waiting, e.g. for a database lock, so a slow task looks like a blocked one.
     *
     * @param blockedAfter the task is considered as blocked if it neither interrupts nor ends within this time
     */
    public static Step untilBlocked(final Task task, final Duration blockedAfter) {
        return new Step(task, Mode.BLOCKED, null, blockedAfter);
    }

    Task getTask() {
        return task;
    }

    Optional<Duration> getBlockedAfter() {
        return Optional.ofNullable(blockedAfter);
    }

    boolean isDone(final TaskRunner runner) {
        return switch (mode) {
            case NEXT, BLOCKED -> true;
            case CHECKPOINT -> !runner.isFinished() && checkpoint.equals(runner.getCheckpoint());
            case END -> runner.isFinished();
        };
    }

    @Override
    public String toString() {
        return switch (mode) {
            case NEXT -> "";
            case CHECKPOINT -> " until '" + checkpoint + "'";
            case BLOCKED -> " until blocked";
            case END -> " until end";
        };
    }
}
