package be.imgn.mimir.engine;

import be.imgn.mimir.DataType;
import be.imgn.mimir.Result;
import be.imgn.mimir.exec.Outcome;
import org.jspecify.annotations.Nullable;

/** A result whose rows were all computed before it was returned. */
final class MaterializedResult implements Result {

    private final Outcome outcome;
    private int position = -1;

    MaterializedResult(Outcome outcome) {
        this.outcome = outcome;
    }

    @Override
    public int columnCount() {
        return outcome.names().size();
    }

    @Override
    public String columnName(int column) {
        return outcome.names().get(column);
    }

    @Override
    public DataType columnType(int column) {
        return outcome.types().get(column);
    }

    @Override
    public boolean next() {
        if (position + 1 >= outcome.rows().size()) {
            return false;
        }
        position++;
        return true;
    }

    @Override
    public @Nullable Object get(int column) {
        return outcome.rows().get(position)[column];
    }

    @Override
    public long updateCount() {
        return outcome.updateCount();
    }

    @Override
    public void close() {
        position = outcome.rows().size();
    }
}
