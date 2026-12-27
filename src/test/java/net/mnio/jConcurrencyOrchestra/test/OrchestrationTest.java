package net.mnio.jConcurrencyOrchestra.test;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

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
}
