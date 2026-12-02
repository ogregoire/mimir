package be.imgn.mimir.benchmarks;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;

/** What can be measured; the lower-case name of a scenario selects it on the command line. */
enum Scenario {
    FSYNC,
    LOAD,
    LOOKUP,
    RANGE,
    SCAN,
    INSERT,
    UPDATE,
    TRANSACTION,
    JDBC,
    LARGE,
    INDEXES,
    VERSIONS,
    SPACE,
    LOG;

    private static final Map<Scenario, BiConsumer<Harness, Report>> RUNNERS = runners();

    private static Map<Scenario, BiConsumer<Harness, Report>> runners() {
        Map<Scenario, BiConsumer<Harness, Report>> runners = new EnumMap<>(Scenario.class);
        runners.put(FSYNC, Structure::fsync);
        runners.put(LOAD, Workloads::load);
        runners.put(LOOKUP, Workloads::lookup);
        runners.put(RANGE, Workloads::range);
        runners.put(SCAN, Workloads::scan);
        runners.put(INSERT, Workloads::insert);
        runners.put(UPDATE, Workloads::update);
        runners.put(TRANSACTION, Workloads::transaction);
        runners.put(JDBC, Workloads::jdbc);
        runners.put(LARGE, Workloads::large);
        runners.put(INDEXES, Structure::indexes);
        runners.put(VERSIONS, Structure::versions);
        runners.put(SPACE, Structure::space);
        runners.put(LOG, Structure::log);
        return runners;
    }

    void run(Harness harness, Report report) {
        Objects.requireNonNull(RUNNERS.get(this)).accept(harness, report);
    }
}
