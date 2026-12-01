package be.imgn.mimir;

import java.io.Serial;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The single exception type thrown by the engine.
 *
 * <p>Every failure carries a five-character SQLSTATE code, following the PostgreSQL error code table wherever
 * PostgreSQL defines one for the condition.
 */
public final class MimirException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String sqlState;

    /**
     * Creates an exception.
     *
     * @param sqlState the five-character SQLSTATE code
     * @param message the human-readable description
     * @throws IllegalArgumentException if {@code sqlState} is not five characters long
     */
    public MimirException(String sqlState, String message) {
        this(sqlState, message, null);
    }

    /**
     * Creates an exception with a cause.
     *
     * @param sqlState the five-character SQLSTATE code
     * @param message the human-readable description
     * @param cause the underlying failure, if any
     * @throws IllegalArgumentException if {@code sqlState} is not five characters long
     */
    public MimirException(String sqlState, String message, @Nullable Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        Objects.requireNonNull(sqlState, "sqlState");
        if (sqlState.length() != SqlState.LENGTH) {
            throw new IllegalArgumentException("SQLSTATE must be 5 characters: " + sqlState);
        }
        this.sqlState = sqlState;
    }

    /**
     * Returns the SQLSTATE code of this failure.
     *
     * @return the five-character SQLSTATE code
     */
    public String sqlState() {
        return sqlState;
    }
}
