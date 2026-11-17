package nu.fgv.migration.propose;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Rules;
import nu.fgv.migration.archive.SpexSheets;
import nu.fgv.migration.archive.SpexSheets.NumberRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The numbers of each spex folder, for the proposals that match files to numbers, and the source keys Spexipedia's
 * proposal gives them, so other applications refer to them before their ids are known.
 */
@Component
public class SpexData {

    private static final Logger log = LoggerFactory.getLogger(SpexData.class);

    private final ArchivePlacer placer;
    private final Rules rules;
    private final MigrationProperties properties;
    private Map<String, List<NumberRow>> numbers;
    private final List<String> unknownColumns = new ArrayList<>();

    public SpexData(final ArchivePlacer placer, final Rules rules, final MigrationProperties properties) {
        this.placer = placer;
        this.rules = rules;
        this.properties = properties;
    }

    public static String numberKey(final String spexFolder, final NumberRow number) {
        return "archive:" + spexFolder + "/Musik/" + number.row();
    }

    /** A reference to the number's id in Spexipedia, filled in when Spexipedia's proposal has been applied. */
    public static String numberRef(final String spexFolder, final NumberRow number) {
        return "ref:spexipedia:" + numberKey(spexFolder, number);
    }

    public synchronized List<NumberRow> numbers(final String spexFolder) {
        if (numbers == null) {
            numbers = new HashMap<>();
            for (final ArchivePlacer.Placed placed : placer.place("spexipedia", Set.of("spexipedia.numbers"))) {
                try {
                    numbers.putIfAbsent(placed.spexKey(), SpexSheets.numbers(properties.archiveRoot().resolve(placed.file().path()), rules, unknownColumns));
                } catch (final IOException | RuntimeException e) {
                    log.warn("Could not read {}: {}", placed.file().path(), e.getMessage());
                }
            }
            if (!unknownColumns.isEmpty()) {
                log.warn("Columns of the music spreadsheets that number-columns.tsv does not name: {}", unknownColumns);
            }
        }
        return numbers.getOrDefault(spexFolder, List.of());
    }

    public List<String> unknownColumns() {
        return unknownColumns;
    }
}
