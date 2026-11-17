package nu.fgv.migration.propose;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Rules;
import nu.fgv.migration.Text;
import nu.fgv.migration.archive.ArchiveFile;
import nu.fgv.migration.archive.Documents;
import nu.fgv.migration.archive.Inventory;
import nu.fgv.migration.archive.SpexSheets.NumberRow;
import nu.fgv.migration.propose.NumberMatcher.NumberMatch;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The song register ({@code Spexlåtregister.xlsx}, placed by the rule {@code spexipedia.register}): for each number
 * the record and track it is on, and the spex book it is in. Its columns are named in {@code register-columns.tsv}.
 * A row is linked to a number of the archive's music spreadsheets by the spex (year and title) and its position and
 * title there.
 */
@Component
public class SongRegister {

    private static final Logger log = LoggerFactory.getLogger(SongRegister.class);
    private static final Pattern BOOK = Pattern.compile("^(\\d+)(?:\\.0+)?\\s*(t?)$", Pattern.CASE_INSENSITIVE);

    /**
     * One row. {@code catalogue} is as written ("ccd-004"); {@code book} the spex book's number, {@code textOnly} when
     * the book has only the words.
     */
    public record Entry(String sheet, int row, @Nullable Integer year, String spex, @Nullable Integer position, String title,
                        String recordTitle, String catalogue, @Nullable Integer track, @Nullable Integer book, boolean textOnly) {

        public String source() {
            return sheet + " row " + (row + 1);
        }
    }

    /** A number of a spex folder that a row names. */
    public record Linked(String spexFolder, NumberRow number, NumberMatch match) {
    }

    private final ArchivePlacer placer;
    private final SpexData spexData;
    private final Inventory inventory;
    private final Rules rules;
    private final MigrationProperties properties;
    private List<Entry> entries;
    private List<String> folders;

    public SongRegister(final ArchivePlacer placer, final SpexData spexData, final Inventory inventory, final Rules rules,
                        final MigrationProperties properties) {
        this.placer = placer;
        this.spexData = spexData;
        this.inventory = inventory;
        this.rules = rules;
        this.properties = properties;
    }

    public synchronized List<Entry> entries() {
        if (entries == null) {
            entries = new ArrayList<>();
            placer.place("spexipedia", Set.of("spexipedia.register")).stream().findFirst().ifPresentOrElse(placed -> {
                final Path file = properties.archiveRoot().resolve(placed.file().path());

                rules.registerColumns().forEach((sheet, columns) -> {
                    try {
                        read(sheet, columns, Documents.rows(file, sheet));
                    } catch (final IOException | RuntimeException e) {
                        log.warn("Could not read the sheet {} of {}: {}", sheet, placed.file().path(), e.getMessage());
                    }
                });
                log.info("{} rows of the song register {}", entries.size(), placed.file().path());
            }, () -> log.info("No song register in the archive (rule spexipedia.register)"));
        }
        return entries;
    }

    /** The rows of the record with this catalogue number, however written ("ccd-004", "CCD 004"). */
    public List<Entry> onRecord(final String catalogue) {
        final String key = catalogueKey(catalogue);

        return entries().stream().filter(e -> !e.catalogue().isBlank() && catalogueKey(e.catalogue()).equals(key)).toList();
    }

    /** The catalogue numbers of the register, as first written, with their rows. */
    public Map<String, List<Entry>> records() {
        final Map<String, String> written = new LinkedHashMap<>();
        final Map<String, List<Entry>> records = new LinkedHashMap<>();

        for (final Entry entry : entries()) {
            if (!entry.catalogue().isBlank()) {
                final String name = written.computeIfAbsent(catalogueKey(entry.catalogue()), k -> entry.catalogue());

                records.computeIfAbsent(name, k -> new ArrayList<>()).add(entry);
            }
        }
        return records;
    }

    /** The number the row names, matched in the spex' music spreadsheet. */
    public Optional<Linked> link(final Entry entry) {
        final Optional<String> folder = folder(entry);

        if (folder.isEmpty() || entry.title().isBlank()) {
            return Optional.empty();
        }

        final List<NumberRow> numbers = spexData.numbers(folder.get());
        final String name = (entry.position() == null ? "" : entry.position() + " ") + entry.title();

        return new NumberMatcher(numbers, properties.matchThreshold()).match(name, "")
                .map(match -> new Linked(folder.get(), match.number(), match));
    }

    /** The archive's spex folder of the row: the same year and a title like it, or without a year the one title. */
    public Optional<String> folder(final Entry entry) {
        final String title = entry.spex().replaceFirst("^\\?", "").strip();

        if (title.isBlank() || title.contains(",")) {
            return Optional.empty();
        }

        String best = null;
        double bestScore = 0;
        int candidates = 0;

        for (final String folder : folders()) {
            final String year = folder.substring(0, 4);
            final String folderTitle = folder.substring(5);

            if (entry.year() != null && !year.equals(String.valueOf(entry.year()))) {
                continue;
            }

            final double score = similar(rules.spexTitle(folderTitle), title);

            if (score >= 0.75) {
                candidates++;
            }
            if (score > bestScore) {
                bestScore = score;
                best = folder;
            }
        }
        // Without a year, a title that several spex have (Cæsarion) names none of them
        return bestScore >= 0.75 && (entry.year() != null || candidates == 1) ? Optional.ofNullable(best) : Optional.empty();
    }

    public static String catalogueKey(final String catalogue) {
        return catalogue.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "").replaceFirst("^([a-z]+)0*(\\d)", "$1$2");
    }

    private static double similar(final String a, final String b) {
        final String x = Text.key(a);
        final String y = Text.key(b);

        if (x.equals(y)) {
            return 1;
        }
        if (x.length() > 3 && y.length() > 3 && (x.startsWith(y + " ") || y.startsWith(x + " "))) {
            return 0.9;
        }
        return Text.similarity(a, b);
    }

    private synchronized List<String> folders() {
        if (folders == null) {
            final Set<String> found = new LinkedHashSet<>();

            inventory.load().stream().map(ArchiveFile::spexFolder).filter(f -> !f.isEmpty()).forEach(found::add);
            folders = List.copyOf(found);
        }
        return folders;
    }

    private void read(final String sheet, final Map<String, String> columns, final List<List<String>> rows) {
        if (rows.isEmpty()) {
            log.warn("The song register has no sheet {}", sheet);
            return;
        }

        final Map<String, Integer> at = new LinkedHashMap<>();
        final List<String> header = rows.getFirst();

        for (int c = 0; c < header.size(); c++) {
            final String field = columns.get(Text.key(header.get(c)));

            if (field != null) {
                at.putIfAbsent(field, c);
            }
        }
        for (int r = 1; r < rows.size(); r++) {
            final List<String> row = rows.get(r);
            final String title = cell(row, at, "title");
            final String catalogue = cell(row, at, "catalogue");
            final String book = cell(row, at, "spexbok");

            if (title.isBlank() && catalogue.isBlank()) {
                continue;
            }

            final Matcher m = BOOK.matcher(book);

            entries.add(new Entry(sheet, r, number(cell(row, at, "year")), cell(row, at, "spex"), number(cell(row, at, "position")),
                    title, cell(row, at, "recordTitle"), catalogue, number(cell(row, at, "track")),
                    m.matches() ? Integer.valueOf(m.group(1)) : null, m.matches() && !m.group(2).isEmpty()));
        }
    }

    private static String cell(final List<String> row, final Map<String, Integer> at, final String field) {
        final Integer c = at.get(field);

        return c == null || c >= row.size() ? "" : row.get(c).strip();
    }

    private static @Nullable Integer number(final String text) {
        final Matcher m = Pattern.compile("^(\\d+)(?:[.,]0+)?$").matcher(text.strip());

        return m.matches() ? Integer.valueOf(m.group(1)) : null;
    }
}
