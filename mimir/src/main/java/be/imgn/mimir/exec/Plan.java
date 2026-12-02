package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import java.util.ArrayList;
import java.util.List;

/**
 * An executable query with the description of its result.
 *
 * @param root the operator producing the result rows
 * @param names the result column names
 * @param types the result column types
 */
record Plan(Operator root, List<String> names, List<DataType> types) {

    Scope scope(String qualifier) {
        List<Scope.Entry> entries = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            entries.add(new Scope.Entry(qualifier, names.get(i), types.get(i)));
        }
        return new Scope(entries);
    }
}
