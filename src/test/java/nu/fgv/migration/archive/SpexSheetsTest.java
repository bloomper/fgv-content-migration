package nu.fgv.migration.archive;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Rules;
import nu.fgv.migration.archive.SpexSheets.NumberRow;
import nu.fgv.migration.propose.NumberMatcher;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SpexSheetsTest {

    @TempDir
    Path folder;

    private Path sheet(final String... rows) throws Exception {
        final Path file = folder.resolve("sheet.xlsx");

        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(file)) {
            final var sheet = workbook.createSheet("Blad1");

            for (int r = 0; r < rows.length; r++) {
                final String[] cells = rows[r].split("\\|", -1);
                final var row = sheet.createRow(r);

                for (int c = 0; c < cells.length; c++) {
                    row.createCell(c).setCellValue(cells[c]);
                }
            }
            workbook.write(out);
        }
        return file;
    }

    @Test
    void scenesFollowActsAndIntervals() throws Exception {
        final var scenes = SpexSheets.scenes(sheet("Scen|Plats", "AKT I|", "Scen 1|Vid trädet", "Scen 2|Värdshuset", "Paus|",
                "AKT II|", "Scen 1|Skeppet"));

        assertThat(scenes).extracting(s -> s.act() + "." + s.position() + " " + s.place() + (s.intervalAfter() ? " paus" : ""))
                .containsExactly("1.1 Vid trädet", "1.2 Värdshuset paus", "2.1 Skeppet");
    }

    @Test
    void creditCellsAreSplitIntoNames() {
        assertThat(SpexSheets.names("Pelle, Kalle och Lisa / Bo")).containsExactly("Pelle", "Kalle", "Lisa", "Bo");
        assertThat(SpexSheets.names("?")).isEmpty();
    }

    @Test
    void placeholdersInTheSheetAreNotValues() throws Exception {
        final Rules rules = new Rules(new MigrationProperties(folder, folder, "", "x", "", Map.of(), "", 0.82, 3));
        final var numbers = SpexSheets.numbers(sheet("Ordning|Titel|Typ|Ur|Första strofen|Originalsång",
                "0|Ouvertyr|Ospecificerad|-|-|", "1|Ballad|sång|Hair|?|–", "2|Final|Final|n/a|Hej, hopp|Original"), rules, new java.util.ArrayList<>());

        assertThat(numbers).hasSize(3);
        assertThat(numbers.get(0).position()).isZero();
        assertThat(numbers.get(0).fields()).doesNotContainKeys("kind", "fromWork", "firstLine");
        assertThat(numbers.get(1).fields()).containsEntry("kind", "sång").containsEntry("fromWork", "Hair").doesNotContainKeys("firstLine", "originalTitle");
        assertThat(numbers.get(2).fields()).containsEntry("firstLine", "Hej, hopp").containsEntry("originalTitle", "Original")
                .doesNotContainKey("fromWork");
    }

    @Test
    void filesMatchNumbersByPositionAndTitle() {
        final List<NumberRow> numbers = List.of(
                new NumberRow(1, 1, "Haralds entré", Map.of(), Map.of()),
                new NumberRow(2, 2, "Stamträdets sång", Map.of(), Map.of()),
                new NumberRow(3, 19, "Bålbeaten", Map.of(), Map.of()));
        final NumberMatcher matcher = new NumberMatcher(numbers, 0.82);

        assertThat(matcher.match("19 Bålbeaten", "Primär Ljudinspelning")).hasValueSatisfying(m -> {
            assertThat(m.number().row()).isEqualTo(3);
            assertThat(m.how()).isEqualTo("exact");
        });
        assertThat(matcher.match("Stamträdets sång (genrep)", "Övrigt")).hasValueSatisfying(m -> assertThat(m.number().row()).isEqualTo(2));
        assertThat(matcher.match("02", "Primär Arrangemang")).hasValueSatisfying(m -> assertThat(m.how()).isEqualTo("fuzzy"));
        assertThat(matcher.match("Helt annat", "Övrigt")).isEmpty();
    }

    @Test
    void aNumberedFolderAboveANamelessFileNamesTheNumberWhenTheTitleAgrees() {
        final List<NumberRow> numbers = List.of(
                new NumberRow(1, 8, "MockasInsikt I", Map.of(), Map.of()),
                new NumberRow(2, 2, "Scenbyte 1 -- TTTetris", Map.of(), Map.of()));
        final NumberMatcher matcher = new NumberMatcher(numbers, 0.82);

        assertThat(matcher.match("Mockas Insikt Del I - Bass Guitar", List.of("8. MockasInsikt Del 1", "Övrigt", "Arrangemang")))
                .hasValueSatisfying(m -> assertThat(m.number().row()).isEqualTo(1));
        // Further up the path, below the instrument folders
        assertThat(matcher.match("Flute", List.of("Stämmor", "8. MockasInsikt Del 1", "Övrigt")))
                .hasValueSatisfying(m -> assertThat(m.number().row()).isEqualTo(1));
        // The folder's number agrees with a number, its title does not: left to a person
        assertThat(matcher.match("kroningssang - Bass Guitar", List.of("2. Kröningssång", "Arrangemang"))).isEmpty();
    }
}
