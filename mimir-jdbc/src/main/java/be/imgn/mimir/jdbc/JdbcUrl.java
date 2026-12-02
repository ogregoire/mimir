package be.imgn.mimir.jdbc;

import be.imgn.mimir.Durability;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.util.Locale;
import java.util.Properties;
import org.jspecify.annotations.Nullable;

/**
 * A parsed JDBC URL: {@code jdbc:mimir:file:<directory>[?durability=sync|relaxed]}. Settings in the URL win over the
 * same keys in the connection properties.
 *
 * @param directory the database directory
 * @param durability how safe a commit is when it returns
 */
record JdbcUrl(Path directory, Durability durability) {

    static final String DURABILITY = "durability";

    private static final String FILE = "file:";
    private static final String INVALID = "08001";

    static JdbcUrl parse(String url, @Nullable Properties properties) throws SQLException {
        String rest = url.substring(MimirDriver.URL_PREFIX.length());
        if (!rest.startsWith(FILE)) {
            throw rest.startsWith("mem:") || rest.startsWith("//")
                    ? Errors.unsupported("this kind of database (" + url + ")")
                    : invalid("unknown Mimir URL " + url + "; expected jdbc:mimir:file:<directory>");
        }
        int query = rest.indexOf('?');
        String path = query < 0 ? rest.substring(FILE.length()) : rest.substring(FILE.length(), query);
        if (path.isEmpty()) {
            throw invalid("the URL names no database directory: " + url);
        }
        String setting = properties == null ? null : properties.getProperty(DURABILITY);
        for (String pair : query < 0 ? new String[0] : rest.substring(query + 1).split("&")) {
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            if (!DURABILITY.equals(key)) {
                throw invalid("unknown setting '" + key + "' in " + url);
            }
            setting = pair.substring(equals + 1);
        }
        return new JdbcUrl(Path.of(path), durability(setting));
    }

    private static Durability durability(@Nullable String setting) throws SQLException {
        if (setting == null) {
            return Durability.SYNC;
        }
        try {
            return Durability.valueOf(setting.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("durability must be sync or relaxed, not '" + setting + "'");
        }
    }

    private static SQLException invalid(String message) {
        return new SQLNonTransientConnectionException(message, INVALID);
    }
}
