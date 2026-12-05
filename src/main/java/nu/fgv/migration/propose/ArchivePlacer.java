package nu.fgv.migration.propose;

import nu.fgv.migration.Rules;
import nu.fgv.migration.Rules.Placement;
import nu.fgv.migration.apps.Kinds;
import nu.fgv.migration.apps.SpexCatalog;
import nu.fgv.migration.apps.SpexCatalog.SpexMatch;
import nu.fgv.migration.archive.ArchiveFile;
import nu.fgv.migration.archive.Inventory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Places the archive's files for one application by the folder rules: each file with the rule that matched it and
 * the spex it belongs to, when the target takes its type of file (targets.tsv). Copies (the same SHA-256) are placed
 * once, the copy in a {@code Primär} folder first.
 */
@Component
public class ArchivePlacer {

    /**
     * A placed file. {@code spexKey} is the spex folder, or for a file outside one, its name; {@code kind} the name of
     * the application's kind for it, or null.
     */
    public record Placed(ArchiveFile file, Placement placement, String spexKey, SpexMatch spex, String kind) {

        public Optional<UUID> spexId() {
            return spex.spex().map(SpexCatalog.Spex::id);
        }

        /** The proposal group: the spex folder, or its revival. */
        public String groupKey() {
            return spex.spex().filter(SpexCatalog.Spex::revival).map(s -> spexKey + " – nyuppsättning " + s.year()).orElse(spexKey);
        }

        public Map<String, Object> matchNote() {
            return Records.match(spex.how(), spex.score(), spex.why());
        }
    }


    private final Inventory inventory;
    private final Rules rules;
    private final Kinds kinds;
    private final SpexCatalog catalog;

    /** The kind of the target the placement names: its own, or the one whose name or alias the folder has. */
    private String kind(final String target, final Placement placement) {
        if (placement.text().isEmpty()) {
            return null;
        }
        if (!placement.fromPath()) {
            return placement.text();
        }
        return kinds.match(target, placement.text()).map(Kinds.Kind::name)
                .orElse(placement.fallback().isEmpty() ? placement.text() : placement.fallback());
    }

    public ArchivePlacer(final Inventory inventory, final Rules rules, final Kinds kinds, final SpexCatalog catalog) {
        this.inventory = inventory;
        this.rules = rules;
        this.kinds = kinds;
        this.catalog = catalog;
    }

    /** Every file a rule sends to one of the targets (e.g. {@code spexflix.video}). */
    public List<Placed> place(final String app, final Set<String> targets) {
        final List<Placed> placed = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        final Map<String, SpexMatch> matches = new LinkedHashMap<>();

        for (final ArchiveFile file : inventory.load()) {
            final Optional<Placement> placement = rules.place(file.path(),
                    (target, kind) -> !target.startsWith(app + ".") || kinds.known(target, kind));

            if (placement.isEmpty()) {
                continue;
            }

            final Optional<String> taken = targets.stream()
                    .filter(t -> placement.get().is(t) && rules.takes(placement.get(), t, file.path())).sorted().findFirst();

            if (taken.isEmpty()) {
                continue;
            }

            final String target = taken.get();

            if (!seen.add(target + "\t" + file.sha256())) {
                continue;
            }

            final String mode = placement.get().rule().spex();
            final SpexMatch spex;
            String spexKey = file.spexFolder();

            switch (mode) {
                case "revival" -> spex = matches.computeIfAbsent(spexKey + "\t" + file.folder(), k -> catalog.revival(file.spexFolder(), file.path()));
                case "name" -> {
                    spexKey = file.baseName().strip();
                    spex = matches.computeIfAbsent(spexKey, catalog::folder);
                }
                case "none" -> {
                    // A document of FGV's own: grouped by its folder, of no spex
                    spexKey = file.folder();
                    spex = new SpexMatch(Optional.empty(), "own", 1, "of no spex: FGV's own");
                }
                case "title" -> {
                    // A synopsis needs no spex: one that names none is FGV's own, grouped by its name
                    final SpexMatch named = catalog.title(file.baseName());

                    spex = named.spex().isPresent() ? named : new SpexMatch(Optional.empty(), "own", 1, "of no spex: FGV's own");
                    spexKey = named.spex().map(s -> s.year() + " " + s.title()).orElse(file.baseName());
                }
                default -> spex = matches.computeIfAbsent(spexKey, catalog::folder);
            }

            placed.add(new Placed(file, placement.get(), spexKey, spex, kind(target, placement.get())));
        }
        return placed;
    }

}
