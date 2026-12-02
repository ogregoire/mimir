package be.imgn.mimir.benchmarks;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Runs the benchmarks and appends their results to a report file.
 *
 * <p>The arguments name the scenarios to run (see {@link Scenario}), all of them when there is none. System properties:
 * {@code mimir.bench.seconds}, the length of a timed run (default 5); {@code mimir.bench.dir}, where the databases are
 * created (default {@code mimir-benchmarks/target/benchmarks}); {@code mimir.bench.report}, the report file (default
 * {@code mimir-benchmarks/target/benchmarks.txt}); {@code mimir.bench.profiles}, a directory in which a Flight Recorder
 * profile of every measurement and its summary are written (default: no profile).
 */
public final class Benchmarks {

    private static final String TARGET = "mimir-benchmarks/target/";
    private static final long SECONDS = 5;

    private Benchmarks() {}

    /**
     * Runs the scenarios named by the arguments.
     *
     * @param args the names of the scenarios, none for all
     * @throws IllegalArgumentException if a name is not that of a scenario
     */
    public static void main(String[] args) {
        List<Scenario> scenarios = new ArrayList<>();
        for (String name : args) {
            scenarios.add(Scenario.valueOf(name.toUpperCase(Locale.ROOT)));
        }
        if (scenarios.isEmpty()) {
            scenarios.addAll(List.of(Scenario.values()));
        }
        long seconds = Long.getLong("mimir.bench.seconds", SECONDS);
        String profiles = System.getProperty("mimir.bench.profiles");
        Harness harness = new Harness(
                Path.of(System.getProperty("mimir.bench.dir", TARGET + "benchmarks")),
                seconds,
                profiles == null ? null : new Profiler(Path.of(profiles)));
        Report report = new Report(Path.of(System.getProperty("mimir.bench.report", TARGET + "benchmarks.txt")));
        report.line("# " + LocalDate.now(ZoneOffset.UTC) + ", Java " + Runtime.version() + ", "
                + Runtime.getRuntime().availableProcessors() + " processors, " + System.getProperty("os.name") + " "
                + System.getProperty("os.version") + ", timed runs of " + seconds + " s");
        for (Scenario scenario : scenarios) {
            report.line("## " + scenario.name().toLowerCase(Locale.ROOT));
            scenario.run(harness, report);
        }
    }
}
