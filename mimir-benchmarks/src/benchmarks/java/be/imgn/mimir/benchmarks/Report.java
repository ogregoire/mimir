package be.imgn.mimir.benchmarks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/** The file the results are appended to, one line per measurement. */
final class Report {

    private final Path file;

    Report(Path file) {
        this.file = file;
    }

    /** Appends a line as it is. */
    void line(String text) {
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, text + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Appends a single value. */
    void value(String name, double value, String unit) {
        line(String.format(Locale.ROOT, "%-62s %,14.1f %s", name, value, unit));
    }

    /** Appends a rate with how far its two timed runs were apart, and the failed operations if there were any. */
    void rate(String name, Harness.Measured measured, String unit) {
        String failures = measured.failures() == 0 ? "" : "  failures=" + measured.failures();
        line(String.format(
                Locale.ROOT,
                "%-62s %,14.0f %-14s spread %4.1f%%%s",
                name,
                measured.rate(),
                unit,
                measured.spread(),
                failures));
    }
}
