package be.imgn.mimir.benchmarks;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingFile;

/**
 * Turns a Flight Recorder file into tables: where the samples were taken (self time), which engine methods were on the
 * stack (inclusive time), which engine package was innermost, and what was allocated and by which engine method.
 */
final class ProfileSummary {

    /** The event sampling what threads execute. */
    static final String EXECUTION = "jdk.ExecutionSample";

    /** The event sampling what threads allocate. */
    static final String ALLOCATION = "jdk.ObjectAllocationSample";

    private static final String ENGINE = "be.imgn.mimir.";
    private static final String BENCHMARKS = ENGINE + "benchmarks.";
    private static final Pattern LAMBDA_ADDRESS = Pattern.compile("\\.0x[0-9a-f]+");
    private static final int TOP = 40;
    private static final double PERCENT = 100;

    private final Map<String, Long> self = new HashMap<>();
    private final Map<String, Long> inclusive = new HashMap<>();
    private final Map<String, Long> packages = new HashMap<>();
    private final Map<String, Long> allocated = new HashMap<>();
    private final Map<String, Long> allocators = new HashMap<>();
    private long samples;
    private long bytes;

    private ProfileSummary() {}

    /** Summarises a recording. */
    static String of(Path file) throws IOException {
        ProfileSummary summary = new ProfileSummary();
        for (RecordedEvent event : RecordingFile.readAllEvents(file)) {
            String type = event.getEventType().getName();
            RecordedStackTrace stack = event.getStackTrace();
            if (stack == null || stack.getFrames().isEmpty()) {
                continue;
            }
            if (EXECUTION.equals(type)) {
                summary.executed(stack.getFrames());
            } else if (ALLOCATION.equals(type)) {
                summary.allocated(event, stack.getFrames());
            }
        }
        return summary.text();
    }

    private void executed(List<RecordedFrame> frames) {
        samples++;
        self.merge(name(frames.get(0)), 1L, Long::sum);
        Set<String> seen = new HashSet<>();
        for (RecordedFrame frame : frames) {
            String name = name(frame);
            if (engine(frame) && seen.add(name)) {
                inclusive.merge(name, 1L, Long::sum);
            }
        }
        packages.merge(innermostPackage(frames), 1L, Long::sum);
    }

    private void allocated(RecordedEvent event, List<RecordedFrame> frames) {
        long weight = event.getLong("weight");
        bytes += weight;
        allocated.merge(event.getClass("objectClass").getName(), weight, Long::sum);
        String allocator = "(outside the engine)";
        for (RecordedFrame frame : frames) {
            if (engine(frame)) {
                allocator = name(frame);
                break;
            }
        }
        allocators.merge(allocator, weight, Long::sum);
    }

    private static boolean engine(RecordedFrame frame) {
        String type = frame.getMethod().getType().getName();
        return type.startsWith(ENGINE) && !type.startsWith(BENCHMARKS);
    }

    private static String name(RecordedFrame frame) {
        String type = frame.getMethod().getType().getName();
        String shown = type.startsWith(ENGINE) ? type.substring(ENGINE.length()) : type;
        return LAMBDA_ADDRESS.matcher(shown).replaceAll("") + "."
                + frame.getMethod().getName();
    }

    private static String innermostPackage(List<RecordedFrame> frames) {
        for (RecordedFrame frame : frames) {
            if (engine(frame)) {
                String type = frame.getMethod().getType().getName();
                return type.substring(0, type.lastIndexOf('.'));
            }
        }
        return "(outside the engine)";
    }

    private String text() {
        StringBuilder out = new StringBuilder();
        out.append("execution samples: ").append(samples).append('\n');
        table(out, "self time, by method", self, samples);
        table(out, "inclusive time, by engine method", inclusive, samples);
        table(out, "time by innermost engine package (what it calls in the JDK included)", packages, samples);
        out.append("\nsampled allocation: ").append(bytes).append(" bytes\n");
        table(out, "allocation, by class", allocated, bytes);
        table(out, "allocation, by innermost engine method", allocators, bytes);
        return out.toString();
    }

    private static void table(StringBuilder out, String title, Map<String, Long> counts, long total) {
        out.append('\n').append(title).append('\n');
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(TOP)
                .forEach(entry -> out.append(String.format(
                        Locale.ROOT,
                        "%6.1f%%  %s%n",
                        PERCENT * entry.getValue() / Math.max(1, total),
                        entry.getKey())));
    }
}
