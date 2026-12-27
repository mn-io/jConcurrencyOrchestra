package net.mnio.jConcurrencyOrchestra.test;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class TaskWrapperTest {

    @Test
    public void handlesExceptionWithoutMessage() throws Exception {
        final TaskWrapper task = new TaskWrapper("no-message") {
            @Override
            public void toBeCalled() {
                throw new IllegalStateException();
            }
        };

        assertFalse(new OrchestratedInterruptServiceImpl().start(task));
        assertFalse(task.hasExceptionMessage("anything"));
        assertTrue(task.hasExceptionType(IllegalStateException.class));
        assertTrue(task.hasExceptionType(RuntimeException.class));
        assertFalse(task.hasExceptionType(IllegalArgumentException.class));
    }
}
