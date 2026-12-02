package be.imgn.mimir.jdbc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Date;

/**
 * Reads {@code java.util.Date} values, kept apart from the code that works with {@code java.sql.Date} because the two
 * classes share their simple name.
 *
 * <p>JDBC is defined in terms of these classes, so their use cannot be avoided here.
 */
@SuppressWarnings("JavaUtilDate")
final class UtilDates {

    /** The class of every legacy date, including the {@code java.sql} ones. */
    static final Class<?> TYPE = Date.class;

    private UtilDates() {}

    /** The point in time a legacy date means; a timestamp keeps its nanoseconds. */
    static Instant instant(Object date) {
        return date instanceof Timestamp timestamp
                ? timestamp.toInstant()
                : Instant.ofEpochMilli(((Date) date).getTime());
    }
}
