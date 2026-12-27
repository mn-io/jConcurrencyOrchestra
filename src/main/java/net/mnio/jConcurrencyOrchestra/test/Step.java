package net.mnio.jConcurrencyOrchestra.test;

import java.util.Objects;

/**
 * Part of a running order: runs a task until it reaches a certain point.
 */
public final class Step {

    private final Task task;

    private final Mode mode;

    private final String checkpoint;

    private enum Mode {NEXT, CHECKPOINT, END}

    private Step(final Task task, final Mode mode, final String checkpoint) {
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

    Task getTask() {
        return task;
    }

    boolean isDone(final TaskWrapper wrapper) {
        return switch (mode) {
            case NEXT -> true;
            case CHECKPOINT -> !wrapper.isFinished() && checkpoint.equals(wrapper.getCheckpoint());
            case END -> wrapper.isFinished();
        };
    }

    @Override
    public String toString() {
        return switch (mode) {
            case NEXT -> "";
            case CHECKPOINT -> " until '" + checkpoint + "'";
            case END -> " until end";
        };
    }
}
