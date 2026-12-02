package be.imgn.mimir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import be.imgn.mimir.type.Casts;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the SQL scripts under {@code src/test/resources/sql}, each against a fresh database.
 *
 * <p>A script is a sequence of blocks separated by blank lines. The first line of a block is a directive:
 * {@code statement ok}, {@code statement count N}, {@code statement error SQLSTATE}, {@code query} (SQL, a line of four
 * dashes, then the expected rows with {@code |} between values), {@code reopen}, or {@code session NAME}, which makes
 * the following blocks run in another session of the same database, opened when first named ({@code main} is the one a
 * script starts in). Lines starting with {@code #} are comments.
 */
class SqlScriptTest {

    private static final Path SCRIPTS = Path.of("src", "test", "resources", "sql");
    private static final String MAIN_SESSION = "main";
    private static final String SESSION_DIRECTIVE = "session ";

    @TempDir
    Path temp;

    @TestFactory
    Stream<DynamicTest> scripts() throws IOException {
        List<Path> files;
        try (Stream<Path> stream = Files.list(SCRIPTS)) {
            files = stream.filter(p -> p.toString().endsWith(".test")).sorted().toList();
        }
        assertThat(files).isNotEmpty();
        return files.stream()
                .map(file -> DynamicTest.dynamicTest(file.getFileName().toString(), () -> run(file)));
    }

    private void run(Path file) throws IOException {
        Path directory = Files.createTempDirectory(temp, "db");
        Database database = Mimir.open(directory);
        try {
            Map<String, Session> sessions = new HashMap<>();
            Session session = database.connect();
            sessions.put(MAIN_SESSION, session);
            int line = 1;
            for (String block : Files.readString(file).split("\n[ \t]*\n", -1)) {
                String trimmed = block.strip();
                if (!trimmed.isEmpty() && !trimmed.lines().allMatch(l -> l.startsWith("#"))) {
                    String where = file.getFileName() + ":" + (line + leadingComments(block));
                    Database opened = database;
                    if ("reopen".equals(trimmed)) {
                        database.close();
                        database = Mimir.open(directory);
                        session = database.connect();
                        sessions.clear();
                        sessions.put(MAIN_SESSION, session);
                    } else if (trimmed.startsWith(SESSION_DIRECTIVE)) {
                        session = sessions.computeIfAbsent(
                                trimmed.substring(SESSION_DIRECTIVE.length()).strip(), name -> opened.connect());
                    } else {
                        runBlock(session, trimmed, where);
                    }
                }
                line += (int) block.chars().filter(c -> c == '\n').count() + 2;
            }
        } finally {
            database.close();
        }
    }

    private static int leadingComments(String block) {
        int count = 0;
        for (String line : block.split("\n", -1)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                break;
            }
            count++;
        }
        return count;
    }

    private static void runBlock(Session session, String block, String where) {
        List<String> lines =
                new ArrayList<>(block.lines().filter(l -> !l.startsWith("#")).toList());
        String[] directive = lines.remove(0).strip().split(" +", -1);
        int separator = lines.indexOf("----");
        String sql = String.join("\n", separator < 0 ? lines : lines.subList(0, separator));
        if ("query".equals(directive[0])) {
            List<String> expected = separator < 0 ? List.of() : lines.subList(separator + 1, lines.size());
            assertThat(query(session, sql, where)).as(where).containsExactlyElementsOf(expected);
        } else if ("error".equals(directive[1])) {
            try (Result result = session.execute(sql)) {
                while (result.next()) {
                    assertThat(result.columnCount()).isPositive();
                }
                fail(where + ": expected SQLSTATE " + directive[2] + " but the statement succeeded");
            } catch (MimirException e) {
                assertThat(e.sqlState()).as(where + ": " + e.getMessage()).isEqualTo(directive[2]);
            }
        } else {
            try (Result result = session.execute(sql)) {
                if ("count".equals(directive[1])) {
                    assertThat(result.updateCount()).as(where).isEqualTo(Long.parseLong(directive[2]));
                }
            } catch (MimirException e) {
                fail(where + ": " + e.sqlState() + " " + e.getMessage(), e);
            }
        }
    }

    private static List<String> query(Session session, String sql, String where) {
        List<String> rows = new ArrayList<>();
        try (Result result = session.execute(sql)) {
            while (result.next()) {
                StringBuilder row = new StringBuilder();
                for (int i = 0; i < result.columnCount(); i++) {
                    Object value = result.get(i);
                    row.append(i == 0 ? "" : "|").append(value == null ? "NULL" : Casts.format(value));
                }
                rows.add(row.toString());
            }
        } catch (MimirException e) {
            fail(where + ": " + e.sqlState() + " " + e.getMessage(), e);
        }
        return rows;
    }
}
