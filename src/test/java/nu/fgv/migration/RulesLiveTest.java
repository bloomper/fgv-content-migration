package nu.fgv.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

/**
 * Places a list of real archive paths (tab-separated, the path last) by the rules and writes what each target and
 * each unplaced folder got: {@code ARCHIVE_PATHS=<file> RULES_OUT=<file> ./gradlew test --tests '*RulesLiveTest'}.
 */
@EnabledIfEnvironmentVariable(named = "ARCHIVE_PATHS", matches = ".+")
class RulesLiveTest {

    @Test
    void placesTheArchive() throws Exception {
        final Rules rules = new Rules(new MigrationProperties(Path.of("/archive"), Files.createTempDirectory("rules"), "", "", "", Map.of(), "", 0.82, 200));
        final Map<String, long[]> counts = new TreeMap<>();

        for (final String line : Files.readAllLines(Path.of(System.getenv("ARCHIVE_PATHS")))) {
            final String[] f = line.split("\t");
            final String path = Text.nfc(f[f.length - 1]);
            final long size = Long.parseLong(f[0]);
            final String key = rules.place(path, (t, k) -> true).map(p -> p.rule().target() + "  ← " + p.rule().pattern())
                    .orElseGet(() -> {
                        final String[] parts = path.split("/");

                        return "(none) " + (parts[0].matches("(19|20)\\d\\d .+") ? "<spex>" : parts[0]) + (parts.length > 2 ? "/" + parts[1] : "");
                    });

            counts.computeIfAbsent(key, k -> new long[2])[0]++;
            counts.get(key)[1] += size;
        }

        final StringBuilder out = new StringBuilder();

        counts.forEach((key, n) -> out.append("%6d %8d MB  %s%n".formatted(n[0], n[1] / 1_000_000, key)));
        Files.writeString(Path.of(System.getenv("RULES_OUT")), out);
    }
}
