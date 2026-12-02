package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import org.jspecify.annotations.Nullable;

/**
 * A compiled expression with its static type.
 *
 * @param eval the compiled expression
 * @param type the type of its values; {@code UNKNOWN} for string literals, nulls and parameters
 * @param constant whether the value depends on neither the row nor the parameters
 */
record Typed(Eval eval, DataType type, boolean constant) {

    private static final Object[] NO_VALUES = new Object[0];

    static Typed constant(@Nullable Object value, DataType type) {
        return new Typed((row, params) -> value, type, true);
    }

    /** The value of a constant expression. */
    @Nullable
    Object value() {
        return eval.eval(NO_VALUES, NO_VALUES);
    }

    /** Evaluates a constant expression once and for all; other expressions are returned as is. */
    Typed folded() {
        return constant ? constant(value(), type) : this;
    }
}
