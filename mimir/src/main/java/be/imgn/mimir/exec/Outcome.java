package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import java.util.List;

/**
 * What executing a statement produced.
 *
 * @param names the result column names; empty if the statement returns no rows
 * @param types the result column types
 * @param rows the result rows
 * @param updateCount the number of rows the statement changed
 */
public record Outcome(List<String> names, List<DataType> types, List<Object[]> rows, long updateCount) {

    /**
     * Returns the outcome of a statement that produces no rows.
     *
     * @param updateCount the number of rows the statement changed
     * @return the outcome
     */
    public static Outcome count(long updateCount) {
        return new Outcome(List.of(), List.of(), List.of(), updateCount);
    }
}
