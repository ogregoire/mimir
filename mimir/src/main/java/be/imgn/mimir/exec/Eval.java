package be.imgn.mimir.exec;

import org.jspecify.annotations.Nullable;

/** A compiled scalar expression. */
@FunctionalInterface
public interface Eval {

    /**
     * Evaluates the expression.
     *
     * @param row the current input row
     * @param params the statement parameters
     * @return the value, or null for SQL NULL
     */
    @Nullable
    Object eval(Object[] row, Object[] params);
}
