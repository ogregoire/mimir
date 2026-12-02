package be.imgn.mimir.benchmarks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import jdk.jfr.Recording;
import org.jspecify.annotations.Nullable;

/** Records a Flight Recorder profile of the timed runs of each measurement, and summarises it next to it. */
final class Profiler {

    private static final Duration PERIOD = Duration.ofMillis(5);

    private final Path directory;
    private @Nullable Recording recording;

    Profiler(Path directory) {
        this.directory = directory;
    }

    /** Starts sampling where threads execute and what they allocate, and recording their waits and file forces. */
    void start() {
        Recording started = new Recording();
        started.enable(ProfileSummary.EXECUTION).withPeriod(PERIOD);
        started.enable(ProfileSummary.ALLOCATION);
        for (String wait : ProfileSummary.WAITS) {
            started.enable(wait).withoutThreshold();
        }
        started.enable(ProfileSummary.FORCE).withoutThreshold();
        started.start();
        recording = started;
    }

    /** Stops sampling and writes {@code <name>.jfr} and its summary {@code <name>.txt}. */
    void stop(String name) {
        Recording started = recording;
        if (started == null) {
            return;
        }
        recording = null;
        String base = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        Path file = directory.resolve(base + ".jfr");
        try (started) {
            Files.createDirectories(directory);
            started.stop();
            started.dump(file);
            Files.writeString(directory.resolve(base + ".txt"), ProfileSummary.of(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
