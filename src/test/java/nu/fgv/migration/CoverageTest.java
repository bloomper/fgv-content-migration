package nu.fgv.migration;

import nu.fgv.migration.Coverage.Status;
import nu.fgv.migration.apps.Apps;
import nu.fgv.migration.apps.Kinds;
import nu.fgv.migration.archive.Inventory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The dry run of the folder rules: where a file goes, or why not, with the applications' kinds as last saved when
 * they cannot be reached.
 */
class CoverageTest {

    @TempDir
    Path work;

    private Coverage coverage;

    @BeforeEach
    void setUp() throws Exception {
        final MigrationProperties properties = new MigrationProperties(Path.of("/archive"), work, "", "", "", Map.of(), "", 0.82, 200);
        final Apps unreachable = new Apps(properties, JsonMapper.builder().build()) {
            @Override
            public JsonNode graphql(final String app, final String query, final Map<String, Object> variables) {
                throw new IllegalStateException("not reachable");
            }
        };

        Files.createDirectories(work.resolve("kinds"));
        Files.writeString(work.resolve("kinds/spexgram.album.json"), """
                {"albumKinds": [{"nameSv": "Föreställning", "nameEn": "Show", "aliases": ["bilder"]},
                                {"nameSv": "Övrigt", "nameEn": "Other", "aliases": []}]}""");
        Files.writeString(work.resolve("kinds/archive.document.json"), """
                {"documentKinds": [{"nameSv": "Pressklipp", "nameEn": "Press cuttings", "aliases": ["recensioner"]}]}""");
        coverage = new Coverage(new Inventory(properties), new Rules(properties), new Kinds(unreachable, properties), properties);
    }

    @Test
    void aFileGoesToEachTargetThatTakesItsType() {
        assertThat(coverage.outcome("1987 Montgomery/Allmänt/Sminkning/Bilder/IMG 1.jpg"))
                .satisfies(o -> assertThat(o.status()).isEqualTo(Status.MAPPED))
                .satisfies(o -> assertThat(o.targets()).containsExactly(Map.entry("spexgram.album", "Sminkning (new)")));
        assertThat(coverage.outcome("1987 Montgomery/Allmänt/Sminkning/Instruktioner.pdf").targets())
                .containsExactly(Map.entry("archive.document", "Sminkning (new)"));
        assertThat(coverage.outcome("1987 Montgomery/Allmänt/Pressklipp/GP 1987.pdf").targets())
                .containsExactly(Map.entry("archive.document", "Pressklipp"));
    }

    @Test
    void saysWhyAFileIsNotMapped() {
        assertThat(coverage.outcome("1987 Montgomery/Allmänt/Budget.xlsx"))
                .satisfies(o -> assertThat(o.status()).isEqualTo(Status.LEFT_OUT))
                .satisfies(o -> assertThat(o.where()).startsWith("the committees' working files"));
        assertThat(coverage.outcome("3. Sångböcker/Sånghäfte_2001.pdf").targets()).containsExactly(Map.entry("archive.document", "Sångbok (new)"));
        assertThat(coverage.outcome("1987 Montgomery/Allmänt/Direction/Turnéer/LOMBARDI.TTF"))
                .satisfies(o -> assertThat(o.status()).isEqualTo(Status.NOT_TAKEN))
                .satisfies(o -> assertThat(o.where()).startsWith("font: not a type"));
        // PostScript is refused by the archive whatever its type (refused.tsv)
        assertThat(coverage.outcome("3. Sångböcker/Logga.eps").status()).isEqualTo(Status.NOT_TAKEN);
        assertThat(coverage.outcome("4. Nytt/x.pdf").status()).isEqualTo(Status.NO_RULE);
    }

    @Test
    void aKindFromAFolderIsTheApplicationsKindWithThatNameOrAlias() {
        assertThat(coverage.outcome("1987 Montgomery/Bilder/Övrigt/Bilder/a.jpg").targets())
                .containsExactly(Map.entry("spexgram.album", "Föreställning"));
        assertThat(coverage.outcome("1987 Montgomery/Bilder/Övrigt/Lina/a.jpg").targets())
                .containsExactly(Map.entry("spexgram.album", "Övrigt"));
    }

    @Test
    void writesTheReport() throws Exception {
        Files.writeString(work.resolve("inventory.tsv"), """
                aa\t100\t0\t1987 Montgomery/Allmänt/Pressklipp/GP.pdf
                bb\t200\t0\t1987 Montgomery/Allmänt/Budget.xlsx
                aa\t100\t0\t1987 Montgomery/Allmänt/PR/Pressklipp/GP.pdf
                """);
        coverage.run();

        assertThat(Files.readString(work.resolve("coverage.md")))
                .contains("| archive.document | 2 | 1 |")
                .contains("| the committees' working files: budgets, invoices, contacts, sponsor letters, work in progress | 1 |")
                .contains("as last saved in work/kinds");
        assertThat(Files.readAllLines(work.resolve("coverage.tsv"))).hasSize(4);
    }
}
