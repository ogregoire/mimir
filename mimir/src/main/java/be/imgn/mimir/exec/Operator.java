package be.imgn.mimir.exec;

import org.jspecify.annotations.Nullable;

/** A node of an execution plan that produces rows on demand. */
public interface Operator {

    /**
     * Prepares the operator for a new execution.
     *
     * @param context the parameters and the view of the data to run with
     */
    void open(ExecContext context);

    /**
     * Produces the next row.
     *
     * @return the row, or null when there are no more
     */
    Object @Nullable [] next();

    /** Releases what the execution holds, here and in the inputs. The operator can be opened again afterwards. */
    void close();

    /**
     * Appends a one-line description of this operator and, indented below it, of its inputs.
     *
     * @param out where to write
     * @param depth the indentation level
     */
    void explain(StringBuilder out, int depth);
}
