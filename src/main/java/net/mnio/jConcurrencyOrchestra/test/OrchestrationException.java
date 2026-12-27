package net.mnio.jConcurrencyOrchestra.test;

/**
 * The tasks could not be executed as orchestrated.
 */
public class OrchestrationException extends RuntimeException {

    OrchestrationException(final String message) {
        this(message, null);
    }

    OrchestrationException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
