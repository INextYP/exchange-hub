package dev.exchangehub.app.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Deadlocks are prevented by one lock order (task row first, then its outbox row), kept in one class. A race test could not
 * prove that (it would be green or red by luck), so the proof is structural: no row lock is taken anywhere else.
 */
class LockingStructureTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final String ALLOWED = "dev/exchangehub/app/common/RowLocks.java";
    private static final Pattern LOCK = Pattern.compile("for\\s+update|LockModeType|PESSIMISTIC|\\bforShare\\b|for\\s+no\\s+key\\s+update", Pattern.CASE_INSENSITIVE);

    @Test
    void rowLocksAreTakenOnlyInRowLocks() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = MAIN.relativize(f).toString().replace('\\', '/');
                if (rel.equals(ALLOWED)) {
                    continue;
                }
                List<String> lines = Files.readAllLines(f);
                for (int i = 0; i < lines.size(); i++) {
                    String t = lines.get(i).strip();
                    boolean comment = t.startsWith("*") || t.startsWith("//") || t.startsWith("/*");
                    if (!comment && LOCK.matcher(t).find()) {
                        offenders.add(rel + ":" + (i + 1) + "  " + t);
                    }
                }
            }
        }
        assertThat(offenders).as("row locks outside RowLocks (task first, then outbox)").isEmpty();
    }

    @Test
    void theScanActuallySeesTheLocksInRowLocks() throws IOException {
        String source = Files.readString(MAIN.resolve(ALLOWED));
        assertThat(LOCK.matcher(source).find()).as("the pattern must match what RowLocks does, or the scan proves nothing").isTrue();
    }
}
