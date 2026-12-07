package nu.fgv.migration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The migration's rules, kept as data (content-import.md, 6.3): tab-separated files in {@code rules/}, one rule per
 * line, {@code #} for comments. A file of the same name in the work folder's {@code rules/} replaces the built-in one,
 * so a rule can change without a new build.
 */
@Component
public class Rules {

    private static final Logger log = LoggerFactory.getLogger(Rules.class);

    /**
     * Where a file goes: the first rule whose pattern matches its path.
     *
     * @param target e.g. {@code spexipedia.poster}, {@code spexgram.album} or {@code skip}
     * @param kind   a kind's name, {@code {kind}} or {@code {folder}} for one taken from the path, with an optional
     *               {@code |fallback} for when no kind has that name or alias; empty for none
     * @param spex   {@code revival} when the file belongs to a revival of the folder's spex, else empty
     */
    public record FolderRule(PathPattern pattern, String target, String kind, String spex, String note) {
    }

    /**
     * A matching rule, and the kind it names: {@code text} is the rule's kind or the folder name taken from the path,
     * {@code fromPath} whether it was taken from the path, and {@code fallback} the kind for when no kind has that name.
     */
    public record Placement(FolderRule rule, String text, boolean fromPath, String fallback, String folder) {

        /** Whether the rule sends the file to the target; a rule may name several, joined by {@code +}. */
        public boolean is(final String target) {
            return targets().contains(target);
        }

        /** The targets the rule names, without the types a target may be narrowed to ({@code archive.document:document}). */
        public List<String> targets() {
            return Arrays.stream(rule.target().split("\\+")).map(t -> t.split(":", 2)[0].strip()).toList();
        }

        /** Whether the rule leaves the file out: {@code skip}, or {@code pending} for what has no application yet. */
        public boolean leftOut() {
            return is("skip") || is("pending");
        }
    }

    private final MigrationProperties properties;
    private final List<FolderRule> folders;
    private final Map<String, String> spexTitles;
    private final Map<String, String> revivalYears;
    private final Map<String, String> information;
    private final Map<String, String> numberColumns;
    private final Map<String, String> wikiFields;
    private final Map<String, String> extensions;
    private final Map<String, String> targetTypes;
    private final Map<String, java.util.Set<String>> refused = new LinkedHashMap<>();
    private final Map<String, Map<String, String>> registerColumns = new LinkedHashMap<>();

    public Rules(final MigrationProperties properties) {
        this.properties = properties;
        this.folders = table("folders.tsv").stream()
                .map(row -> new FolderRule(PathPattern.compile(row[0]), row[1], at(row, 2), at(row, 3), at(row, 4)))
                .toList();
        this.spexTitles = map("spex-titles.tsv", true);
        this.revivalYears = map("revival-years.tsv", true);
        this.information = map("information.tsv", false);
        this.numberColumns = map("number-columns.tsv", false);
        this.wikiFields = map("wiki-fields.tsv", false);
        this.extensions = map("extensions.tsv", true);
        this.targetTypes = map("targets.tsv", false);
        for (final String[] row : table("refused.tsv")) {
            refused.put(row[0], Arrays.stream(at(row, 1).split(",")).map(String::strip).filter(e -> !e.isEmpty()).collect(java.util.stream.Collectors.toSet()));
        }
        for (final String[] row : table("register-columns.tsv")) {
            registerColumns.computeIfAbsent(row[0], k -> new LinkedHashMap<>()).put(Text.key(at(row, 1)), at(row, 2));
        }
    }

    /**
     * The first rule for the path whose kind, if taken from the path, is accepted by {@code knownKind}; a rule with a
     * fallback always applies.
     */
    public Optional<Placement> place(final String path, final java.util.function.BiPredicate<String, String> knownKind) {
        final String flat = flatten(path);

        for (final FolderRule rule : folders) {
            final Optional<PathPattern.Match> match = rule.pattern().match(flat);

            if (match.isEmpty()) {
                continue;
            }

            final String folder = parentName(path);
            final String kind = rule.kind();

            if (!kind.startsWith("{")) {
                return Optional.of(new Placement(rule, kind, false, "", folder));
            }

            final String[] parts = kind.split("\\|", 2);
            final String captured = "{folder}".equals(parts[0]) ? folder : match.get().group("kind").orElse(folder);

            if (parts.length > 1 || rule.pattern().listsKinds() || knownKind.test(rule.target().split("\\+")[0].split(":", 2)[0], captured)) {
                return Optional.of(new Placement(rule, captured, true, parts.length > 1 ? parts[1] : "", folder));
            }
        }
        return Optional.empty();
    }

    /**
     * Whether the placed file is of a type the target takes: the types the rule narrows the target to, else the
     * target's in {@code targets.tsv}; {@code *} or a target not listed takes any. Extensions the target's application
     * refuses whatever the type ({@code refused.tsv}) are never taken.
     */
    public boolean takes(final Placement placement, final String target, final String path) {
        final int dot = path.lastIndexOf('.');

        if (dot >= 0 && refused.getOrDefault(target, java.util.Set.of()).contains(path.substring(dot + 1).toLowerCase(java.util.Locale.ROOT))) {
            return false;
        }

        String types = targetTypes.getOrDefault(target, "*");

        for (final String named : placement.rule().target().split("\\+")) {
            final String[] parts = named.split(":", 2);

            if (parts.length == 2 && parts[0].strip().equals(target)) {
                types = parts[1];
            }
        }
        return "*".equals(types.strip()) || Arrays.stream(types.split(",")).map(String::strip).anyMatch(mediaType(path)::equals);
    }

    /** The sheets of the song register to read, each with its columns (by header, as keys) and the fields they hold. */
    public Map<String, Map<String, String>> registerColumns() {
        return registerColumns;
    }

    /** The year of the revival that a year named in a spex folder's path stands for (revival-years.tsv), else the year itself. */
    public String revivalYear(final String folder, final String year) {
        return revivalYears.getOrDefault(Text.key(folder + " " + year), year);
    }

    /** The Spexipedia title for an archive folder's title, when they are spelled differently. */
    public String spexTitle(final String folderTitle) {
        return spexTitles.getOrDefault(Text.key(folderTitle), folderTitle);
    }

    /** The field of a spex page that a row of the Information spreadsheet fills, or {@code fact:<kind>}. */
    public Optional<String> informationField(final String field) {
        return Optional.ofNullable(information.get(field.strip()));
    }

    /** What a column of the music spreadsheet becomes: a number field, {@code credit:<kind>}, or {@code ignore}. */
    public Optional<String> numberColumn(final String column) {
        return Optional.ofNullable(numberColumns.get(column.strip()));
    }

    /** What an infobox field of the old wiki becomes, e.g. {@code spex.première} → {@code premiere}. */
    public Optional<String> wikiField(final String infobox, final String field) {
        return Optional.ofNullable(wikiFields.get(infobox + "." + field.strip().toLowerCase(java.util.Locale.ROOT)));
    }

    /** image, photo, audio, video, document, spreadsheet, text, print or font, by the file's extension; empty if unknown. */
    public String mediaType(final String path) {
        final int dot = path.lastIndexOf('.');

        return dot < 0 ? "" : extensions.getOrDefault(path.substring(dot + 1).toLowerCase(java.util.Locale.ROOT), "");
    }

    /** "2018 Geronimo/2018 Geronimo/Musik/…" as "2018 Geronimo/Musik/…": a copy of a spex folder inside itself. */
    public static String flatten(final String path) {
        final int slash = path.indexOf('/');

        if (slash > 0) {
            final String first = path.substring(0, slash + 1);

            if (path.startsWith(first, slash + 1)) {
                return path.substring(slash + 1);
            }
        }
        return path;
    }

    public static String parentName(final String path) {
        final String[] parts = path.split("/");

        return parts.length > 1 ? parts[parts.length - 2] : "";
    }

    private static String at(final String[] row, final int i) {
        return row.length > i ? row[i].strip() : "";
    }

    private Map<String, String> map(final String name, final boolean keyed) {
        final Map<String, String> map = new LinkedHashMap<>();

        for (final String[] row : table(name)) {
            map.put(keyed ? Text.key(row[0]) : row[0].strip(), at(row, 1));
        }
        return map;
    }

    private List<String[]> table(final String name) {
        final Path local = properties.work("rules", name);
        final List<String[]> rows = new ArrayList<>();

        try (InputStream in = Files.exists(local) ? Files.newInputStream(local) : new ClassPathResource("rules/" + name).getInputStream()) {
            if (Files.exists(local)) {
                log.info("Rules from {}", local);
            }
            for (final String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\r?\n")) {
                if (!line.isBlank() && !line.startsWith("#")) {
                    rows.add(Arrays.stream(line.split("\t")).map(String::strip).toArray(String[]::new));
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException("Could not read the rules in " + name, e);
        }
        return rows;
    }
}
