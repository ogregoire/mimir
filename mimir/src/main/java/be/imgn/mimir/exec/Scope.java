package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Column;
import be.imgn.mimir.catalog.Table;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** The columns an expression can refer to; a column's position is its index in the input row. */
final class Scope {

    static final Scope EMPTY = new Scope(List.of());

    private final List<Entry> entries;

    Scope(List<Entry> entries) {
        this.entries = List.copyOf(entries);
    }

    static Scope of(Table table, String qualifier) {
        List<Entry> entries = new ArrayList<>();
        for (Column column : table.columns()) {
            entries.add(new Entry(qualifier, column.name(), column.type()));
        }
        return new Scope(entries);
    }

    Scope plus(Scope other) {
        List<Entry> all = new ArrayList<>(entries);
        all.addAll(other.entries);
        return new Scope(all);
    }

    List<Entry> entries() {
        return entries;
    }

    int size() {
        return entries.size();
    }

    /** Counts the columns a reference could mean. */
    int matches(@Nullable String qualifier, String name) {
        int count = 0;
        for (Entry entry : entries) {
            if (entry.name().equals(name) && (qualifier == null || qualifier.equals(entry.qualifier()))) {
                count++;
            }
        }
        return count;
    }

    /** Finds the position of a column, which must exist and be unambiguous. */
    int resolve(@Nullable String qualifier, String name) {
        int found = -1;
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.name().equals(name) && (qualifier == null || qualifier.equals(entry.qualifier()))) {
                if (found >= 0) {
                    throw new MimirException(
                            SqlState.AMBIGUOUS_COLUMN, "column reference \"" + name + "\" is ambiguous");
                }
                found = i;
            }
        }
        if (found < 0) {
            String shown = qualifier == null ? name : qualifier + "." + name;
            throw new MimirException(SqlState.UNDEFINED_COLUMN, "column \"" + shown + "\" does not exist");
        }
        return found;
    }

    /** A visible column. */
    record Entry(@Nullable String qualifier, String name, DataType type) {}
}
