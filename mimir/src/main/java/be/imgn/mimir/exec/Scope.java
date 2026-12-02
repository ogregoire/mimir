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
    private final int unqualified;

    Scope(List<Entry> entries) {
        this(entries, entries.size());
    }

    private Scope(List<Entry> entries, int unqualified) {
        this.entries = List.copyOf(entries);
        this.unqualified = unqualified;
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

    /** Appends columns that only a qualified reference can name, such as those of {@code excluded}. */
    Scope plusQualifiedOnly(Scope other) {
        List<Entry> all = new ArrayList<>(entries);
        all.addAll(other.entries);
        return new Scope(all, entries.size());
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
        for (int i = 0; i < entries.size(); i++) {
            if (names(i, qualifier, name)) {
                count++;
            }
        }
        return count;
    }

    /** Finds the position of a column, which must exist and be unambiguous. */
    int resolve(@Nullable String qualifier, String name) {
        int found = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (names(i, qualifier, name)) {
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

    private boolean names(int index, @Nullable String qualifier, String name) {
        Entry entry = entries.get(index);
        return entry.name().equals(name)
                && (qualifier == null ? index < unqualified : qualifier.equals(entry.qualifier()));
    }

    /** A visible column. */
    record Entry(@Nullable String qualifier, String name, DataType type) {}
}
