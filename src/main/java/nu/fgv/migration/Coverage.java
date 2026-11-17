package nu.fgv.migration;

import nu.fgv.migration.Rules.Placement;
import nu.fgv.migration.apps.Kinds;
import nu.fgv.migration.archive.ArchiveFile;
import nu.fgv.migration.archive.Inventory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

/**
 * A dry run of the folder rules over the whole inventory: for every archive file, the application and kind it would go
 * to, or why it would not. Needs no proposal and, but for the kinds, no application: {@code coverage.md} and
 * {@code coverage.tsv} in the work folder.
 */
@Component
public class Coverage {

    private static final Logger log = LoggerFactory.getLogger(Coverage.class);

    /** What becomes of a file. */
    public enum Status {
        MAPPED("Mapped"),
        PENDING("Pending: worth keeping, but no application takes it yet"),
        LEFT_OUT("Left out by a rule"),
        NOT_TAKEN("Left out: a type of file the target does not take"),
        NO_RULE("No rule");

        final String label;

        Status(final String label) {
            this.label = label;
        }
    }

    /** One file's outcome: {@code where} is the targets and kinds, or the reason; {@code targets} target to kind. */
    public record Outcome(Status status, String where, String rule, Map<String, String> targets) {

        Outcome(final Status status, final String where, final String rule) {
            this(status, where, rule, Map.of());
        }
    }

    private final Inventory inventory;
    private final Rules rules;
    private final Kinds kinds;
    private final MigrationProperties properties;
    private boolean offline;

    public Coverage(final Inventory inventory, final Rules rules, final Kinds kinds, final MigrationProperties properties) {
        this.inventory = inventory;
        this.rules = rules;
        this.kinds = kinds;
        this.properties = properties;
    }

    public void run() throws IOException {
        final List<ArchiveFile> files = inventory.load();
        final Map<Status, long[]> totals = new LinkedHashMap<>();
        final Map<String, Tally> byTarget = new TreeMap<>();
        final Map<String, Tally> byReason = new TreeMap<>();
        final Map<String, Map<String, Tally>> areas = new TreeMap<>();
        final StringBuilder tsv = new StringBuilder("path\tsize\tstatus\twhere\trule\n");
        final Set<String> seen = new HashSet<>();
        long bytes = 0;

        for (final Status status : Status.values()) {
            totals.put(status, new long[2]);
        }
        for (final ArchiveFile file : files.stream().sorted(Comparator.comparing(ArchiveFile::path)).toList()) {
            final Outcome outcome = outcome(file.path());
            final boolean first = seen.add(file.sha256());

            bytes += file.size();
            totals.get(outcome.status())[0]++;
            totals.get(outcome.status())[1] += file.size();
            if (outcome.status() == Status.MAPPED) {
                outcome.targets().forEach((target, kind) -> byTarget.computeIfAbsent(target, t -> new Tally()).add(file, first, kind));
            } else {
                byReason.computeIfAbsent(outcome.status().ordinal() + "\t" + outcome.where(), r -> new Tally()).add(file, first, area(file.path(), 3));
            }
            areas.computeIfAbsent(area(file.path(), 2), a -> new TreeMap<>())
                    .computeIfAbsent(area(file.path(), 3), a -> new Tally()).add(file, first, label(outcome));
            tsv.append(file.path()).append('\t').append(file.size()).append('\t').append(outcome.status()).append('\t')
                    .append(outcome.where()).append('\t').append(outcome.rule()).append('\n');
        }

        final StringBuilder out = new StringBuilder("# Archive coverage\n\n");

        out.append("A dry run of the folder rules (folders.tsv, targets.tsv) over the inventory: %d files, %s. ".formatted(files.size(), size(bytes)))
                .append(offline ? "The applications could not be reached, so a kind taken from a folder's name is shown as the folder names it, "
                        + "with the rule's fallback in brackets. " : "Kinds are the applications' own, matched by name and alias"
                        + (kinds.fromSnapshots() ? ", some as last saved in work/kinds (an application was not reached)" : "") + "; (new) marks a kind the import would create. ")
                .append("Which spex each folder is matched to is in each proposal (`propose`), as it needs Spexipedia.\n\n")
                .append("| | Files | Size |\n|---|---:|---:|\n");
        totals.forEach((status, n) -> out.append("| %s | %d | %s |\n".formatted(status.label, n[0], size(n[1]))));

        out.append("\n## Mapped, by target\n\nUnique: the files left once copies (the same content) are counted once.\n\n")
                .append("| Target | Files | Unique | Size (unique) | Kinds |\n|---|---:|---:|---:|---|\n");
        byTarget.forEach((target, t) -> out.append("| %s | %d | %d | %s | %s |\n".formatted(target, t.files, t.unique, size(t.uniqueBytes), t.top(8))));

        for (final Status status : List.of(Status.PENDING, Status.NOT_TAKEN, Status.LEFT_OUT, Status.NO_RULE)) {
            final Map<String, Tally> reasons = byReason.entrySet().stream().filter(e -> e.getKey().startsWith(status.ordinal() + "\t"))
                    .collect(Collectors.toMap(e -> e.getKey().split("\t", 2)[1], Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));

            if (reasons.isEmpty()) {
                continue;
            }
            out.append("\n## ").append(status.label).append("\n\n| Why | Files | Size | Where |\n|---|---:|---:|---|\n");
            reasons.entrySet().stream().sorted(Comparator.comparingLong((Map.Entry<String, Tally> e) -> -e.getValue().bytes))
                    .forEach(e -> out.append("| %s | %d | %s | %s |\n".formatted(cell(e.getKey()), e.getValue().files, size(e.getValue().bytes), e.getValue().top(5))));
        }

        out.append("\n## By folder\n\nA folder is split into its subfolders when they do not all go the same way.\n\n")
                .append("| Folder | Files | Size | Goes to |\n|---|---:|---:|---|\n");
        areas.forEach((area, children) -> {
            final Tally all = new Tally();

            children.values().forEach(all::merge);
            out.append("| **%s** | %d | %s | %s |\n".formatted(cell(area), all.files, size(all.bytes), all.top(4)));
            if (all.what.size() > 1 && children.size() > 1) {
                children.forEach((child, t) -> out.append("| &nbsp;&nbsp;%s | %d | %s | %s |\n".formatted(
                        cell(child.substring(Math.min(child.length(), area.length() + 1))), t.files, size(t.bytes), t.top(4))));
            }
        });
        Files.writeString(properties.work("coverage.md"), out, StandardCharsets.UTF_8);
        Files.writeString(properties.work("coverage.tsv"), tsv, StandardCharsets.UTF_8);
        log.info("Wrote {} and coverage.tsv", properties.work("coverage.md"));
    }

    /** What becomes of the file at the path. */
    public Outcome outcome(final String path) {
        final Optional<Placement> found = rules.place(path, knownKind());

        if (found.isEmpty()) {
            return new Outcome(Status.NO_RULE, area(path, 2), "");
        }

        final Placement placement = found.get();
        final String rule = placement.rule().pattern().toString();

        if (placement.leftOut()) {
            final String note = placement.rule().note().isEmpty() ? "rule " + rule : placement.rule().note();

            return new Outcome(placement.is("pending") ? Status.PENDING : Status.LEFT_OUT, note, rule);
        }

        final List<String> where = new ArrayList<>();
        final Map<String, String> targets = new LinkedHashMap<>();

        for (final String target : placement.targets()) {
            if (rules.takes(placement, target, path)) {
                final String kind = kind(target, placement);

                targets.put(target, kind);
                where.add(kind.isEmpty() ? target : target + " · " + kind);
            }
        }
        if (where.isEmpty()) {
            final String type = rules.mediaType(path);
            final int dot = path.lastIndexOf('.');
            final String what = !type.isEmpty() ? type : dot > path.lastIndexOf('/') ? "." + path.substring(dot + 1).toLowerCase(Locale.ROOT) + " (unknown type)" : "no extension";

            return new Outcome(Status.NOT_TAKEN, what + ": not a type " + String.join(" or ", placement.targets()) + " takes", rule);
        }
        return new Outcome(Status.MAPPED, String.join(" + ", where), rule, targets);
    }

    private BiPredicate<String, String> knownKind() {
        return (target, kind) -> {
            if (offline) {
                return true;
            }
            try {
                return kinds.known(target, kind);
            } catch (final RuntimeException e) {
                log.warn("Kinds not available ({}): kinds from folder names are taken as named", e.getMessage());
                offline = true;
                return true;
            }
        };
    }

    private String kind(final String target, final Placement placement) {
        if (placement.text().isEmpty() || !kinds.has(target)) {
            // A target without kinds of its own takes a folder's name as a label (an arrangement version's), else nothing
            return placement.fromPath() ? placement.text() : "";
        }
        if (!placement.fromPath()) {
            if (offline) {
                return placement.text();
            }
            try {
                return kinds.match(target, placement.text()).map(Kinds.Kind::name).orElse(placement.text() + " (new)");
            } catch (final RuntimeException e) {
                offline = true;
                return placement.text();
            }
        }
        if (!offline) {
            try {
                final Optional<Kinds.Kind> kind = kinds.match(target, placement.text());

                if (kind.isPresent()) {
                    return kind.get().name();
                }
                return placement.fallback().isEmpty() ? placement.text() + " (new)" : placement.fallback();
            } catch (final RuntimeException e) {
                offline = true;
            }
        }
        return placement.fallback().isEmpty() ? placement.text() : placement.text() + " (else " + placement.fallback() + ")";
    }

    /** The first folders of the path, a spex folder as {@code <spex>}. */
    static String area(final String path, final int depth) {
        final String[] parts = Rules.flatten(path).split("/");
        final List<String> out = new ArrayList<>();

        for (int i = 0; i < Math.min(depth, parts.length - 1); i++) {
            out.add(i == 0 && parts[0].matches("(19|20)\\d\\d .+") ? "<spex>" : parts[i]);
        }
        return out.isEmpty() ? "(top)" : String.join("/", out);
    }

    private static String label(final Outcome outcome) {
        return switch (outcome.status()) {
            case MAPPED -> outcome.where();
            case PENDING -> "pending: " + outcome.where();
            case LEFT_OUT, NOT_TAKEN -> "left out: " + outcome.where();
            case NO_RULE -> "no rule";
        };
    }

    private static String cell(final String text) {
        return text.replace("|", "\\|").replace("<", "&lt;");
    }

    static String size(final long bytes) {
        return bytes >= 1_000_000_000 ? "%.1f GB".formatted(bytes / 1e9) : "%d MB".formatted(Math.round(bytes / 1e6));
    }

    /** Files, their size, and how many go each way. */
    private static final class Tally {

        long files;
        long bytes;
        long unique;
        long uniqueBytes;
        final Map<String, long[]> what = new LinkedHashMap<>();

        void add(final ArchiveFile file, final boolean first, final String way) {
            files++;
            bytes += file.size();
            if (first) {
                unique++;
                uniqueBytes += file.size();
            }
            final long[] n = what.computeIfAbsent(way, w -> new long[2]);

            n[0]++;
            n[1] += file.size();
        }

        void merge(final Tally other) {
            files += other.files;
            bytes += other.bytes;
            unique += other.unique;
            uniqueBytes += other.uniqueBytes;
            other.what.forEach((way, n) -> {
                final long[] mine = what.computeIfAbsent(way, w -> new long[2]);

                mine[0] += n[0];
                mine[1] += n[1];
            });
        }

        /** The ways with the most files, e.g. "Föreställning 120 · Övrigt 3". */
        String top(final int limit) {
            final List<Map.Entry<String, long[]>> ways = what.entrySet().stream().filter(e -> !e.getKey().isEmpty())
                    .sorted(Comparator.comparingLong((Map.Entry<String, long[]> e) -> -e.getValue()[0])).toList();
            final String shown = ways.stream().limit(limit).map(e -> cell(e.getKey()) + " " + e.getValue()[0]).collect(Collectors.joining(" · "));

            return ways.size() > limit ? shown + " · " + (ways.size() - limit) + " more" : shown;
        }
    }
}
