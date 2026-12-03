package be.imgn.mimir.engine;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.Session;
import be.imgn.mimir.SqlState;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The settings a session can read and change with {@code SHOW}, {@code SET} and {@code RESET}. */
final class Settings {

    private static final Pattern DURATION = Pattern.compile("\\s*(\\d+)\\s*(us|ms|s|min|h|d)?\\s*");
    private static final long MICROS_PER_MILLI = 1000;
    private static final long MILLIS_PER_SECOND = 1000;
    private static final long MILLIS_PER_MINUTE = 60_000;
    private static final Map<String, Long> UNITS =
            Map.of("ms", 1L, "s", MILLIS_PER_SECOND, "min", MILLIS_PER_MINUTE, "h", 3_600_000L, "d", 86_400_000L);
    private static final Map<String, Setting> SETTINGS = Map.of(
            "lock_timeout",
            new Setting(
                    Session::lockTimeout, Session::lockTimeout, o -> o.options().lockTimeout()),
            "statement_timeout",
            new Setting(
                    Session::statementTimeout,
                    Session::statementTimeout,
                    o -> o.options().statementTimeout()));

    private Settings() {}

    /**
     * Changes a setting of a session.
     *
     * @param value the new value as written, or null for the value new sessions start with
     * @throws MimirException with SQLSTATE 42704 if there is no such setting, or 22023 if the value is not a time
     */
    static void set(EngineSession session, Engine engine, String name, @Nullable String value) {
        Setting setting = find(name);
        setting.write().accept(session, value == null ? setting.initial().apply(engine) : parse(name, value));
    }

    /** Returns a setting of a session as {@code SHOW} prints it. */
    static String show(Session session, String name) {
        long millis = find(name).read().apply(session).toMillis();
        if (millis == 0) {
            return "0";
        }
        if (millis % MILLIS_PER_MINUTE == 0) {
            return millis / MILLIS_PER_MINUTE + "min";
        }
        return millis % MILLIS_PER_SECOND == 0 ? millis / MILLIS_PER_SECOND + "s" : millis + "ms";
    }

    private static Setting find(String name) {
        Setting setting = SETTINGS.get(name.toLowerCase(Locale.ROOT));
        if (setting == null) {
            throw new MimirException(
                    SqlState.UNDEFINED_OBJECT, "unrecognized configuration parameter \"" + name + "\"");
        }
        return setting;
    }

    /** Reads a time: a number of milliseconds, or a number followed by a unit. */
    private static Duration parse(String name, String value) {
        Matcher matcher = DURATION.matcher(value.toLowerCase(Locale.ROOT));
        if (!matcher.matches()) {
            throw new MimirException(
                    SqlState.INVALID_PARAMETER_VALUE,
                    "invalid value for parameter \"" + name + "\": \"" + value + "\"");
        }
        try {
            long amount = Long.parseLong(matcher.group(1));
            String unit = matcher.group(2);
            if ("us".equals(unit)) {
                return Duration.ofMillis(amount / MICROS_PER_MILLI);
            }
            return Duration.ofMillis(Math.multiplyExact(amount, unit == null ? 1L : UNITS.getOrDefault(unit, 1L)));
        } catch (ArithmeticException | NumberFormatException e) {
            throw new MimirException(
                    SqlState.INVALID_PARAMETER_VALUE,
                    "invalid value for parameter \"" + name + "\": \"" + value + "\"",
                    e);
        }
    }

    /**
     * A setting that is a time.
     *
     * @param read reads it from a session
     * @param write changes it in a session
     * @param initial gives the value new sessions of a database start with
     */
    private record Setting(
            Function<Session, Duration> read,
            BiConsumer<Session, Duration> write,
            Function<Engine, Duration> initial) {}
}
