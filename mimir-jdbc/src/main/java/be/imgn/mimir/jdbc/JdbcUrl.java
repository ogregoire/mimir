package be.imgn.mimir.jdbc;

import be.imgn.mimir.Durability;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A parsed JDBC URL:
 * {@code jdbc:mimir:file:<directory>[?durability=sync|relaxed|async&lockTimeout=ms&statementTimeout=ms]}. Settings in
 * the URL win over the same keys in the connection properties.
 *
 * @param directory the database directory
 * @param durability how safe a commit is when it returns
 * @param lockTimeout how long the connection's statements wait for a lock, zero for no limit
 * @param statementTimeout how long the connection's statements run, zero for no limit
 */
record JdbcUrl(Path directory, Durability durability, Duration lockTimeout, Duration statementTimeout) {

    static final String DURABILITY = "durability";
    static final String LOCK_TIMEOUT = "lockTimeout";
    static final String STATEMENT_TIMEOUT = "statementTimeout";

    private static final Set<String> SETTINGS = Set.of(DURABILITY, LOCK_TIMEOUT, STATEMENT_TIMEOUT);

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
        Map<String, String> settings = given(properties);
        for (String pair : query < 0
                ? List.<String>of()
                : List.of(rest.substring(query + 1).split("&", -1))) {
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            if (!SETTINGS.contains(key)) {
                throw invalid("unknown setting '" + key + "' in " + url);
            }
            settings.put(key, pair.substring(equals + 1));
        }
        return new JdbcUrl(
                Path.of(path),
                durability(settings.get(DURABILITY)),
                millis(LOCK_TIMEOUT, settings.get(LOCK_TIMEOUT)),
                millis(STATEMENT_TIMEOUT, settings.get(STATEMENT_TIMEOUT)));
    }

    /** The settings passed as connection properties; those in the URL replace them. */
    private static Map<String, String> given(@Nullable Properties properties) {
        Map<String, String> settings = new HashMap<>();
        for (String name : SETTINGS) {
            String value = properties == null ? null : properties.getProperty(name);
            if (value != null) {
                settings.put(name, value);
            }
        }
        return settings;
    }

    private static Duration millis(String name, @Nullable String setting) throws SQLException {
        if (setting == null) {
            return Duration.ZERO;
        }
        try {
            long millis = Long.parseLong(setting.strip());
            if (millis >= 0) {
                return Duration.ofMillis(millis);
            }
        } catch (NumberFormatException e) {
            throw invalid(name + " must be a number of milliseconds, not '" + setting + "'");
        }
        throw invalid(name + " cannot be negative");
    }

    private static Durability durability(@Nullable String setting) throws SQLException {
        if (setting == null) {
            return Durability.SYNC;
        }
        try {
            return Durability.valueOf(setting.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("durability must be sync, relaxed or async, not '" + setting + "'");
        }
    }

    private static SQLException invalid(String message) {
        return new SQLNonTransientConnectionException(message, INVALID);
    }
}
