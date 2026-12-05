package nu.fgv.migration.apps;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Rules;
import nu.fgv.migration.Text;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spexipedia's spex (content-import.md, 6.2): a spex folder {@code <year> <title>} is matched by year and title, the
 * title through the alias table first; a revival by the year in a folder's or file's name, or as the only revival.
 */
@Component
public class SpexCatalog {

    public record Spex(UUID id, String year, String title, boolean revival, UUID parentId) {
    }

    /**
     * How a folder was matched.
     *
     * @param how   exact, fuzzy or none
     * @param score the title similarity, 0–1
     */
    public record SpexMatch(Optional<Spex> spex, String how, double score, String why) {

        public static SpexMatch none(final String why) {
            return new SpexMatch(Optional.empty(), "none", 0, why);
        }
    }

    private static final Pattern FOLDER = Pattern.compile("((?:19|20)\\d\\d) (.+)");
    private static final Pattern YEAR = Pattern.compile("(?<!\\d)((?:19|20)\\d\\d)(?!\\d)");

    private final Apps apps;
    private final Rules rules;
    private final MigrationProperties properties;
    private List<Spex> all;

    public SpexCatalog(final Apps apps, final Rules rules, final MigrationProperties properties) {
        this.apps = apps;
        this.rules = rules;
        this.properties = properties;
    }

    public synchronized List<Spex> all() {
        if (all == null) {
            final List<Spex> spex = new ArrayList<>();

            for (final JsonNode node : apps.graphql("spexipedia", "{ spexAll { id year title revival parent { id } } }", Map.of()).path("spexAll")) {
                final JsonNode parent = node.path("parent");

                spex.add(new Spex(UUID.fromString(node.path("id").asString()), node.path("year").asString(),
                        node.path("title").asString(), node.path("revival").asBoolean(),
                        parent.isObject() ? UUID.fromString(parent.path("id").asString()) : null));
            }
            all = spex;
        }
        return all;
    }

    /**
     * The spex of a spex folder: the original of that year and title, else a revival of that year whose original has
     * that title ("1978 Caesarion" is the 1978 revival of Cæsarion).
     */
    public SpexMatch folder(final String folder) {
        final SpexMatch original = original(folder);

        if (original.spex().isPresent()) {
            return original;
        }

        final Matcher m = FOLDER.matcher(folder);

        if (!m.matches()) {
            return original;
        }

        final String title = rules.spexTitle(m.group(2));

        return all().stream()
                .filter(spex -> spex.revival() && spex.year().equals(m.group(1)) && spex.parentId() != null)
                .flatMap(spex -> all().stream().filter(o -> o.id().equals(spex.parentId()))
                        .map(parent -> Map.entry(spex, Text.similarity(parent.title(), title))))
                .filter(e -> e.getValue() >= properties.matchThreshold())
                .max(Map.Entry.comparingByValue())
                .map(best -> new SpexMatch(Optional.of(best.getKey()), best.getValue() == 1 ? "exact" : "fuzzy", best.getValue(),
                        "revival of " + best.getKey().year()))
                .orElse(original);
    }

    private SpexMatch original(final String folder) {
        final Matcher m = FOLDER.matcher(folder);

        if (!m.matches()) {
            return SpexMatch.none("not a spex folder");
        }

        final String title = rules.spexTitle(m.group(2));

        return all().stream()
                .filter(spex -> !spex.revival() && spex.year().equals(m.group(1)))
                .map(spex -> Map.entry(spex, Text.similarity(spex.title(), title)))
                .max(Map.Entry.comparingByValue())
                .map(best -> best.getValue() == 1
                        ? new SpexMatch(Optional.of(best.getKey()), "exact", 1, "year and title")
                        : best.getValue() >= properties.matchThreshold()
                        ? new SpexMatch(Optional.of(best.getKey()), "fuzzy", best.getValue(), "year, title like " + best.getKey().title())
                        : begins(best.getKey().title(), title)
                        ? new SpexMatch(Optional.of(best.getKey()), "fuzzy", properties.matchThreshold(), "year, and the title begins like " + best.getKey().title())
                        : SpexMatch.none("closest spex of " + m.group(1) + " is " + best.getKey().title()
                                         + " (" + Math.round(best.getValue() * 100) + " %); add a line to spex-titles.tsv"))
                .orElseGet(() -> SpexMatch.none("Spexipedia has no spex of " + m.group(1)));
    }

    /**
     * The spex whose title a file name holds, e.g. "Synopsis - Herakles.docx"; only one spex may have it, and the
     * longest title wins over a shorter one it holds.
     */
    public SpexMatch title(final String name) {
        final String key = " " + Text.key(rules.spexTitle(name)) + " ";
        final List<Spex> found = all().stream().filter(spex -> !spex.revival())
                .filter(spex -> Text.key(spex.title()).length() > 3 && key.contains(" " + Text.key(spex.title()) + " "))
                .sorted(Comparator.comparingInt((Spex spex) -> -Text.key(spex.title()).length())).toList();

        if (found.isEmpty()) {
            return SpexMatch.none("no spex title in " + name);
        }

        final String longest = Text.key(found.getFirst().title());

        if (found.stream().filter(spex -> Text.key(spex.title()).equals(longest)).count() > 1) {
            return SpexMatch.none("several spex are called " + found.getFirst().title());
        }
        return new SpexMatch(Optional.of(found.getFirst()), "fuzzy", properties.matchThreshold(), "the title is in the file name");
    }

    /** Whether one title is the other's first words, e.g. "Anna" and "Anna och de tre musketörerna". */
    private static boolean begins(final String a, final String b) {
        final String x = Text.key(a) + " ";
        final String y = Text.key(b) + " ";

        return x.length() > 3 && y.length() > 3 && (x.startsWith(y) || y.startsWith(x));
    }

    /** A revival of the folder's spex: the one whose year the path names, or the only one. */
    public SpexMatch revival(final String folder, final String path) {
        final SpexMatch original = folder(folder);

        if (original.spex().isEmpty()) {
            return original;
        }

        final UUID parent = original.spex().get().id();
        final List<Spex> revivals = all().stream().filter(spex -> parent.equals(spex.parentId()))
                .sorted(Comparator.comparing(Spex::year)).toList();
        final Matcher years = YEAR.matcher(path.substring(Math.min(path.length(), folder.length())));

        while (years.find()) {
            final String year = rules.revivalYear(folder, years.group(1));

            for (final Spex revival : revivals) {
                if (revival.year().equals(year)) {
                    return new SpexMatch(Optional.of(revival), "exact", 1, "revival of " + year);
                }
            }
        }
        // A revival filed with another spex of the same title (the 2008 Cæsarion is the 1953 one's, filed with 1950's)
        final String title = Text.key(original.spex().get().title());
        final Matcher again = YEAR.matcher(path.substring(Math.min(path.length(), folder.length())));

        while (again.find()) {
            final String year = rules.revivalYear(folder, again.group(1));
            final Optional<Spex> other = all().stream().filter(spex -> spex.revival() && spex.year().equals(year)
                    && all().stream().anyMatch(o -> o.id().equals(spex.parentId()) && Text.key(o.title()).equals(title))).findFirst();

            if (other.isPresent()) {
                return new SpexMatch(other, "fuzzy", 0.9, "revival of " + year + " of another " + original.spex().get().title());
            }
        }
        if (revivals.size() == 1) {
            return new SpexMatch(Optional.of(revivals.getFirst()), "fuzzy", 0.9, "the only revival");
        }
        return SpexMatch.none(revivals.isEmpty() ? "Spexipedia has no revival of " + folder
                : "the path names none of the revivals " + revivals.stream().map(Spex::year).toList());
    }
}
