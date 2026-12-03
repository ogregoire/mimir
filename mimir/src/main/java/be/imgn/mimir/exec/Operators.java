package be.imgn.mimir.exec;

import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.storage.HeapCursor;
import be.imgn.mimir.tx.Snapshot;
import be.imgn.mimir.type.Values;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** The physical operators. */
final class Operators {

    private static final Object[] NO_VALUES = new Object[0];

    private Operators() {}

    private static void line(StringBuilder out, int depth, String text) {
        out.append("  ".repeat(depth)).append(text).append('\n');
    }

    /** Reads every row of a table. */
    static final class SeqScan implements RowSource {
        private final Table table;
        private @Nullable HeapCursor cursor;
        private @Nullable Snapshot snapshot;
        private @Nullable ExecContext running;

        SeqScan(Table table) {
            this.table = table;
        }

        @Override
        public void open(ExecContext context) {
            cursor = table.heap().cursor();
            snapshot = context.snapshot();
            running = context;
        }

        @Override
        public Object @Nullable [] next() {
            HeapCursor scan = cursor;
            Snapshot view = snapshot;
            ExecContext context = running;
            while (scan != null && view != null && context != null && scan.next()) {
                context.check();
                if (view.sees(scan.page(), scan.offset())) {
                    return TableWriter.decode(table, scan.page(), scan.offset(), scan.length());
                }
            }
            return null;
        }

        @Override
        public long tid() {
            HeapCursor scan = cursor;
            return scan == null ? -1 : scan.tid();
        }

        @Override
        public void close() {
            cursor = null;
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, "Seq Scan on " + table.name());
        }
    }

    /** Produces rows computed from expressions that need no input. */
    static final class Rows implements Operator {
        private final List<Eval[]> rows;
        private Object[] params = NO_VALUES;
        private int position;

        Rows(List<Eval[]> rows) {
            this.rows = rows;
        }

        @Override
        public void open(ExecContext context) {
            params = context.params();
            position = 0;
        }

        @Override
        public Object @Nullable [] next() {
            if (position >= rows.size()) {
                return null;
            }
            Eval[] evals = rows.get(position++);
            Object[] row = new Object[evals.length];
            for (int i = 0; i < evals.length; i++) {
                row[i] = evals[i].eval(NO_VALUES, params);
            }
            return row;
        }

        @Override
        public void close() {
            position = rows.size();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, "Values (" + rows.size() + " rows)");
        }
    }

    /** Keeps the rows for which a condition is true. */
    static final class Filter implements Operator {
        private final Operator input;
        private final Eval condition;
        private Object[] params = NO_VALUES;

        Filter(Operator input, Eval condition) {
            this.input = input;
            this.condition = condition;
        }

        @Override
        public void open(ExecContext context) {
            params = context.params();
            input.open(context);
        }

        @Override
        public Object @Nullable [] next() {
            Object[] row = input.next();
            while (row != null && !Boolean.TRUE.equals(condition.eval(row, params))) {
                row = input.next();
            }
            return row;
        }

        @Override
        public void close() {
            input.close();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, "Filter");
            input.explain(out, depth + 1);
        }
    }

    /** Computes output columns from each input row. */
    static final class Project implements Operator {
        private final Operator input;
        private final Eval[] outputs;
        private Object[] params = NO_VALUES;

        Project(Operator input, Eval[] outputs) {
            this.input = input;
            this.outputs = outputs;
        }

        @Override
        public void open(ExecContext context) {
            params = context.params();
            input.open(context);
        }

        @Override
        public Object @Nullable [] next() {
            Object[] row = input.next();
            if (row == null) {
                return null;
            }
            Object[] result = new Object[outputs.length];
            for (int i = 0; i < outputs.length; i++) {
                result[i] = outputs[i].eval(row, params);
            }
            return result;
        }

        @Override
        public void close() {
            input.close();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, "Project (" + outputs.length + " columns)");
            input.explain(out, depth + 1);
        }
    }

    /** Sorts its input in memory. */
    static final class Sort implements Operator {
        private final Operator input;
        private final Eval[] keys;
        private final boolean[] descending;
        private final boolean[] nullsFirst;
        private Iterator<Object[][]> sorted = List.<Object[][]>of().iterator();

        Sort(Operator input, Eval[] keys, boolean[] descending, boolean[] nullsFirst) {
            this.input = input;
            this.keys = keys;
            this.descending = descending;
            this.nullsFirst = nullsFirst;
        }

        @Override
        public void open(ExecContext context) {
            Object[] params = context.params();
            input.open(context);
            List<Object[][]> rows = new ArrayList<>();
            for (Object[] row = input.next(); row != null; row = input.next()) {
                Object[] key = new Object[keys.length];
                for (int i = 0; i < keys.length; i++) {
                    key[i] = keys[i].eval(row, params);
                }
                rows.add(new Object[][] {key, row});
            }
            rows.sort((a, b) -> compare(a[0], b[0]));
            sorted = rows.iterator();
        }

        @Override
        public Object @Nullable [] next() {
            return sorted.hasNext() ? sorted.next()[1] : null;
        }

        @Override
        public void close() {
            sorted = List.<Object[][]>of().iterator();
            input.close();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, "Sort (" + keys.length + " keys)");
            input.explain(out, depth + 1);
        }

        private int compare(Object[] a, Object[] b) {
            for (int i = 0; i < a.length; i++) {
                int order = compare(a[i], b[i], i);
                if (order != 0) {
                    return order;
                }
            }
            return 0;
        }

        private int compare(@Nullable Object a, @Nullable Object b, int key) {
            if (a == null || b == null) {
                if (a == null && b == null) {
                    return 0;
                }
                return (a == null) == nullsFirst[key] ? -1 : 1;
            }
            int order = Values.compare(a, b);
            return descending[key] ? -order : order;
        }
    }

    /** Skips {@code OFFSET} rows, then passes at most {@code LIMIT} rows. */
    static final class Limit implements Operator {
        private final Operator input;
        private final @Nullable Eval limit;
        private final @Nullable Eval offset;
        private long remaining;

        Limit(Operator input, @Nullable Eval limit, @Nullable Eval offset) {
            this.input = input;
            this.limit = limit;
            this.offset = offset;
        }

        @Override
        public void open(ExecContext context) {
            Object[] params = context.params();
            input.open(context);
            Object skip = offset == null ? null : offset.eval(NO_VALUES, params);
            Object count = limit == null ? null : limit.eval(NO_VALUES, params);
            remaining = count == null ? Long.MAX_VALUE : Math.max((Long) count, 0);
            long toSkip = skip == null ? 0 : (Long) skip;
            while (toSkip > 0 && input.next() != null) {
                toSkip--;
            }
        }

        @Override
        public Object @Nullable [] next() {
            if (remaining <= 0) {
                return null;
            }
            remaining--;
            return input.next();
        }

        @Override
        public void close() {
            remaining = 0;
            input.close();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, "Limit");
            input.explain(out, depth + 1);
        }
    }

    /**
     * Join of every kind; the right input is materialised.
     *
     * <p>Without keys every pair of rows is tested (nested loop). With keys the right rows are hashed on theirs and
     * each left row only meets the right rows with an equal key; the join condition is still evaluated in full on those
     * candidates.
     */
    static final class Join implements Operator {
        private final Operator left;
        private final Operator right;
        private final Query.JoinKind kind;
        private final @Nullable Eval condition;
        private int leftWidth;
        private int rightWidth;
        private Object[] params = NO_VALUES;
        private List<Object[]> rightRows = List.of();
        private boolean[] rightMatched = new boolean[0];
        private Object @Nullable [] leftRow;
        private boolean leftMatched;
        private int rightIndex;
        private boolean leftDone;
        private final Eval[] leftKeys;
        private final Eval[] rightKeys;
        private final Map<GroupKey, List<Integer>> buckets = new HashMap<>();
        private @Nullable List<Integer> candidates;
        private @Nullable ExecContext running;

        Join(
                Operator left,
                Operator right,
                Query.JoinKind kind,
                @Nullable Eval condition,
                Eval[] leftKeys,
                Eval[] rightKeys) {
            this.leftKeys = leftKeys;
            this.rightKeys = rightKeys;
            this.left = left;
            this.right = right;
            this.kind = kind;
            this.condition = condition;
        }

        /** Sets the widths of the two inputs, needed to null-extend unmatched rows. */
        Join widths(int leftColumns, int rightColumns) {
            leftWidth = leftColumns;
            rightWidth = rightColumns;
            return this;
        }

        @Override
        public void open(ExecContext context) {
            params = context.params();
            running = context;
            left.open(context);
            right.open(context);
            List<Object[]> rows = new ArrayList<>();
            buckets.clear();
            for (Object[] row = right.next(); row != null; row = right.next()) {
                GroupKey key = key(rightKeys, row);
                if (key != null) {
                    buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(rows.size());
                }
                rows.add(row);
            }
            rightRows = rows;
            rightMatched = new boolean[rows.size()];
            leftRow = null;
            leftDone = false;
            rightIndex = 0;
        }

        @Override
        public Object @Nullable [] next() {
            ExecContext context = Objects.requireNonNull(running);
            while (!leftDone) {
                context.check();
                if (leftRow == null) {
                    Object[] outer = left.next();
                    leftRow = outer;
                    leftMatched = false;
                    rightIndex = 0;
                    leftDone = outer == null;
                    candidates = outer == null || leftKeys.length == 0 ? null : candidates(outer);
                } else {
                    Object[] result = probe(leftRow);
                    if (result != null) {
                        return result;
                    }
                }
            }
            return unmatchedRight();
        }

        @Override
        public void close() {
            rightRows = List.of();
            rightMatched = new boolean[0];
            buckets.clear();
            candidates = null;
            leftRow = null;
            leftDone = true;
            left.close();
            right.close();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, (leftKeys.length == 0 ? "Nested Loop " : "Hash ") + kind + " Join");
            left.explain(out, depth + 1);
            right.explain(out, depth + 1);
        }

        /** Returns the next match of a left row, or its null-extended form, or null when it is used up. */
        private Object @Nullable [] probe(Object[] outer) {
            List<Integer> subset = candidates;
            int limit = subset == null ? rightRows.size() : subset.size();
            while (rightIndex < limit) {
                int index = subset == null ? rightIndex : subset.get(rightIndex);
                rightIndex++;
                Object[] joined = concat(outer, rightRows.get(index));
                if (condition == null || Boolean.TRUE.equals(condition.eval(joined, params))) {
                    leftMatched = true;
                    rightMatched[index] = true;
                    return joined;
                }
            }
            leftRow = null;
            boolean preserve = kind == Query.JoinKind.LEFT || kind == Query.JoinKind.FULL;
            return preserve && !leftMatched ? concat(outer, new Object[rightWidth]) : null;
        }

        /** The key of a row, or null if the join has no keys or a key column is null. */
        private @Nullable GroupKey key(Eval[] keys, Object[] row) {
            if (keys.length == 0) {
                return null;
            }
            Object[] values = new Object[keys.length];
            for (int i = 0; i < keys.length; i++) {
                values[i] = keys[i].eval(row, params);
                if (values[i] == null) {
                    return null;
                }
            }
            return new GroupKey(values);
        }

        private List<Integer> candidates(Object[] outer) {
            GroupKey key = key(leftKeys, outer);
            List<Integer> found = key == null ? null : buckets.get(key);
            return found == null ? List.of() : found;
        }

        private Object @Nullable [] unmatchedRight() {
            if (kind != Query.JoinKind.RIGHT && kind != Query.JoinKind.FULL) {
                return null;
            }
            while (rightIndex < rightRows.size()) {
                int index = rightIndex++;
                if (!rightMatched[index]) {
                    return concat(new Object[leftWidth], rightRows.get(index));
                }
            }
            return null;
        }

        private static Object[] concat(Object[] a, Object[] b) {
            Object[] result = Arrays.copyOf(a, a.length + b.length);
            System.arraycopy(b, 0, result, a.length, b.length);
            return result;
        }
    }

    /** Groups its input and computes aggregates; a row is the group keys followed by the results. */
    static final class Aggregate implements Operator {
        private final Operator input;
        private final Eval[] keys;
        private final List<Aggregates.Spec> aggregates;
        private Iterator<Map.Entry<GroupKey, Aggregates.Accumulator[]>> groups =
                Map.<GroupKey, Aggregates.Accumulator[]>of().entrySet().iterator();

        Aggregate(Operator input, Eval[] keys, List<Aggregates.Spec> aggregates) {
            this.input = input;
            this.keys = keys;
            this.aggregates = aggregates;
        }

        @Override
        public void open(ExecContext context) {
            Object[] params = context.params();
            input.open(context);
            Map<GroupKey, Aggregates.Accumulator[]> map = new LinkedHashMap<>();
            for (Object[] row = input.next(); row != null; row = input.next()) {
                Object[] key = new Object[keys.length];
                for (int i = 0; i < keys.length; i++) {
                    key[i] = keys[i].eval(row, params);
                }
                Aggregates.Accumulator[] state = map.computeIfAbsent(new GroupKey(key), k -> newState());
                for (Aggregates.Accumulator accumulator : state) {
                    accumulator.add(row, params);
                }
            }
            if (map.isEmpty() && keys.length == 0) {
                map.put(new GroupKey(NO_VALUES), newState());
            }
            groups = map.entrySet().iterator();
        }

        @Override
        public Object @Nullable [] next() {
            if (!groups.hasNext()) {
                return null;
            }
            Map.Entry<GroupKey, Aggregates.Accumulator[]> group = groups.next();
            Object[] key = group.getKey().values();
            Object[] row = Arrays.copyOf(key, key.length + aggregates.size());
            for (int i = 0; i < aggregates.size(); i++) {
                row[key.length + i] = group.getValue()[i].result();
            }
            return row;
        }

        @Override
        public void close() {
            groups = Map.<GroupKey, Aggregates.Accumulator[]>of().entrySet().iterator();
            input.close();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, "Aggregate (" + keys.length + " keys, " + aggregates.size() + " aggregates)");
            input.explain(out, depth + 1);
        }

        private Aggregates.Accumulator[] newState() {
            Aggregates.Accumulator[] state = new Aggregates.Accumulator[aggregates.size()];
            for (int i = 0; i < state.length; i++) {
                state[i] = aggregates.get(i).factory().get();
            }
            return state;
        }
    }

    /**
     * Set semantics over one or two inputs: removes duplicates, and with a second input keeps only the rows that are in
     * it ({@code INTERSECT}) or not in it ({@code EXCEPT}).
     */
    static final class Distinct implements Operator {
        private final Operator input;
        private final @Nullable Operator other;
        private final boolean keepIfInOther;
        private final Set<GroupKey> seen = new HashSet<>();
        private final Set<GroupKey> otherRows = new HashSet<>();

        Distinct(Operator input, @Nullable Operator other, boolean keepIfInOther) {
            this.input = input;
            this.other = other;
            this.keepIfInOther = keepIfInOther;
        }

        @Override
        public void open(ExecContext context) {
            seen.clear();
            otherRows.clear();
            input.open(context);
            if (other != null) {
                other.open(context);
                for (Object[] row = other.next(); row != null; row = other.next()) {
                    otherRows.add(new GroupKey(row));
                }
            }
        }

        @Override
        public Object @Nullable [] next() {
            for (Object[] row = input.next(); row != null; row = input.next()) {
                GroupKey key = new GroupKey(row);
                boolean wanted = other == null || otherRows.contains(key) == keepIfInOther;
                if (wanted && seen.add(key)) {
                    return row;
                }
            }
            return null;
        }

        @Override
        public void close() {
            seen.clear();
            otherRows.clear();
            input.close();
            if (other != null) {
                other.close();
            }
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, other == null ? "Distinct" : keepIfInOther ? "Intersect" : "Except");
            input.explain(out, depth + 1);
            if (other != null) {
                other.explain(out, depth + 1);
            }
        }
    }

    /**
     * Multiset semantics over two inputs: every row of the second input pairs off with one equal row of the first, and
     * either the paired rows ({@code INTERSECT ALL}) or the unpaired ones ({@code EXCEPT ALL}) are kept.
     */
    static final class PairOff implements Operator {
        private final Operator input;
        private final Operator other;
        private final boolean keepPaired;
        private final Map<GroupKey, int[]> unpaired = new HashMap<>();

        PairOff(Operator input, Operator other, boolean keepPaired) {
            this.input = input;
            this.other = other;
            this.keepPaired = keepPaired;
        }

        @Override
        public void open(ExecContext context) {
            unpaired.clear();
            input.open(context);
            other.open(context);
            for (Object[] row = other.next(); row != null; row = other.next()) {
                unpaired.computeIfAbsent(new GroupKey(row), key -> new int[1])[0]++;
            }
        }

        @Override
        public Object @Nullable [] next() {
            for (Object[] row = input.next(); row != null; row = input.next()) {
                int[] count = unpaired.get(new GroupKey(row));
                boolean paired = count != null && count[0] > 0;
                if (count != null && paired) {
                    count[0]--;
                }
                if (paired == keepPaired) {
                    return row;
                }
            }
            return null;
        }

        @Override
        public void close() {
            unpaired.clear();
            input.close();
            other.close();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, keepPaired ? "Intersect All" : "Except All");
            input.explain(out, depth + 1);
            other.explain(out, depth + 1);
        }
    }

    /** Produces the rows of its first input, then those of its second: {@code UNION ALL}. */
    static final class Concat implements Operator {
        private final Operator first;
        private final Operator second;
        private boolean firstDone;

        Concat(Operator first, Operator second) {
            this.first = first;
            this.second = second;
        }

        @Override
        public void open(ExecContext context) {
            first.open(context);
            second.open(context);
            firstDone = false;
        }

        @Override
        public Object @Nullable [] next() {
            if (!firstDone) {
                Object[] row = first.next();
                if (row != null) {
                    return row;
                }
                firstDone = true;
            }
            return second.next();
        }

        @Override
        public void close() {
            first.close();
            second.close();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            line(out, depth, "Append");
            first.explain(out, depth + 1);
            second.explain(out, depth + 1);
        }
    }
}
