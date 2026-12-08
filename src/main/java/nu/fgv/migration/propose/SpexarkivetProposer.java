package nu.fgv.migration.propose;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.apps.SpexCatalog;
import nu.fgv.migration.propose.ArchivePlacer.Placed;
import nu.fgv.migration.propose.NumberMatcher.NumberMatch;
import nu.fgv.migration.propose.Proposal.Group;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static nu.fgv.migration.propose.Records.of;

/**
 * Spexarkivet (content-import.md, 6.2, step 4): a document per spex and document kind with a version per file, and an
 * arrangement per number with a version per folder of its files, matched to the number by file name.
 */
@Component
public class SpexarkivetProposer {

    private final ArchivePlacer placer;
    private final SpexData spexData;
    private final MigrationProperties properties;
    private final nu.fgv.migration.Rules rules;

    /** The document kind of arrangement files that match no number. */
    static final String UNMATCHED_KIND = "Arrangemang";

    public SpexarkivetProposer(final ArchivePlacer placer, final SpexData spexData, final MigrationProperties properties,
                               final nu.fgv.migration.Rules rules) {
        this.rules = rules;
        this.placer = placer;
        this.spexData = spexData;
        this.properties = properties;
    }

    public Proposal propose() {
        final Proposal.Builder proposal = Proposal.builder("archive", "archive", "documents", "documentVersions", "arrangements", "arrangementVersions");
        final Set<String> documents = new HashSet<>();
        final List<Map<String, Object>> unmatched = new java.util.ArrayList<>();
        final Map<String, Map<String, Object>> versions = new LinkedHashMap<>();

        for (final Placed placed : placer.place("archive", Set.of("archive.document", "archive.arrangement"))) {
            final Group group = proposal.group(placed.groupKey(), placed.matchNote());
            final String spexId = placed.spexId().map(Object::toString).orElse(null);
            final String path = placed.file().path();
            final Map<String, Object> file = proposal.file(placed.file().sha256(), path, placed.file().name());

            if (placed.placement().is("archive.document")) {
                final String kind = placed.kind();
                final boolean own = "own".equals(placed.spex().how());
                // FGV's own: a document per folder below the top one ("1. Synopsis/Ansgar"), else per file ("3. Sångböcker/Sånghäfte_2001.pdf")
                final boolean perFile = own && !placed.file().folder().contains("/");
                final String document = perFile ? "archive:" + path : "archive:" + placed.groupKey() + "/" + kind;
                final String ownTitle = perFile ? placed.file().baseName() : nu.fgv.migration.Rules.parentName(path);

                if (documents.add(document)) {
                    proposal.add(group, "documents", of("sourceKey", document, "spexId", spexId, "kind", kind,
                            "title", own ? ownTitle : placed.spex().spex().map(SpexCatalog.Spex::title).map(t -> kind + " – " + t).orElse(null)));
                }
                // A document of its own file must not share its key with the version: the archive keeps one kind per key
                proposal.add(group, "documentVersions", of("sourceKey", perFile ? "archive:" + path + "#version" : "archive:" + path, "parentSourceKey", document,
                        "label", FileTitles.humanize(placed.file().baseName()), "recommended", placed.file().primary() ? Boolean.TRUE : null,
                        "files", List.of(of("file", file, "title", placed.file().baseName()))));
                continue;
            }

            final Optional<NumberMatch> number = new NumberMatcher(spexData.numbers(placed.spexKey()), properties.matchThreshold())
                    .match(placed.file().baseName(), foldersAbove(path));

            if (number.isEmpty()) {
                // Matching by name would guess; a file that names no number goes in as a document of its folder, for an editor to sort
                if (!rules.takes(placed.placement(), "archive.document", path)) {
                    proposal.unplaced(path, "matches no number of " + placed.spexKey() + ", and is not a type archive.document takes");
                    continue;
                }

                final String folder = nu.fgv.migration.Rules.parentName(path);
                final String document = "archive:" + placed.file().folder() + "#unmatched";

                if (documents.add(document)) {
                    final Map<String, Object> record = of("sourceKey", document, "spexId", spexId, "kind", UNMATCHED_KIND,
                            "title", placed.spex().spex().map(s -> "Arrangemang – " + s.title() + " – " + folder).orElse("Arrangemang – " + folder));

                    record.put("_note", "files of an arrangement folder that name no number of the spex; sort them by hand");
                    record.put("_folder", placed.file().folder());
                    unmatched.add(proposal.add(group, "documents", record));
                }
                proposal.add(group, "documentVersions", of("sourceKey", "archive:" + path, "parentSourceKey", document,
                        "label", FileTitles.humanize(placed.file().baseName()), "files", List.of(of("file", file, "title", placed.file().baseName()))));
                continue;
            }

            final String arrangement = SpexData.numberKey(placed.spexKey(), number.get().number()) + "/arrangemang";
            final String version = arrangement + "/" + placed.file().folder().substring(placed.spexKey().length()).replaceFirst("^/", "");

            if (documents.add(arrangement)) {
                final Map<String, Object> record = of("sourceKey", arrangement, "numberId", SpexData.numberRef(placed.spexKey(), number.get().number()));

                record.put("_match", number.get().note());
                proposal.add(group, "arrangements", record);
            }
            versions.computeIfAbsent(version, v -> {
                final Map<String, Object> record = of("sourceKey", v, "parentSourceKey", arrangement,
                        "label", placed.kind() != null ? placed.kind() : nu.fgv.migration.Rules.parentName(path),
                        "usedInSpexId", spexId, "recommended", placed.file().primary() ? Boolean.TRUE : null);

                record.put("files", new java.util.ArrayList<Map<String, Object>>());
                return proposal.add(group, "arrangementVersions", record);
            });
            files(versions.get(version)).add(of("file", file, "title", placed.file().baseName()));
        }
        uniqueTitles(unmatched);
        return proposal.build();
    }

    /**
     * Folders called "Orkester" or "Midi" are in every song's folder, so their documents all had one title: two that
     * collide get the folder above too ("5. Låt / Orkester"), and any that still do, a number.
     */
    static void uniqueTitles(final List<Map<String, Object>> documents) {
        final Map<String, List<Map<String, Object>>> byTitle = new LinkedHashMap<>();

        documents.forEach(document -> byTitle.computeIfAbsent(document.get("spexId") + "|" + document.get("title"), k -> new java.util.ArrayList<>()).add(document));
        byTitle.values().stream().filter(same -> same.size() > 1).forEach(same -> {
            final Map<String, Integer> counts = new java.util.HashMap<>();

            for (final Map<String, Object> document : same) {
                final List<String> folders = List.of(String.valueOf(document.get("_folder")).split("/"));
                final String last = folders.getLast();
                final String above = folders.size() > 1 ? folders.get(folders.size() - 2) : null;
                final String title = String.valueOf(document.get("title"));
                final String unique = above == null ? title : title.substring(0, title.length() - last.length()) + above + " / " + last;
                final int n = counts.merge(unique, 1, Integer::sum);

                document.put("title", n > 1 ? unique + " (" + n + ")" : unique);
            }
        });
        documents.forEach(document -> document.remove("_folder"));
    }

    /** The folders above a file, nearest first. */
    static List<String> foldersAbove(final String path) {
        final String[] parts = path.split("/");
        final List<String> folders = new java.util.ArrayList<>();

        for (int i = parts.length - 2; i >= 0; i--) {
            folders.add(parts[i]);
        }
        return folders;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> files(final Map<String, Object> record) {
        return (List<Map<String, Object>>) record.get("files");
    }
}
