package nu.fgv.migration;

import nu.fgv.migration.apps.Applier;
import nu.fgv.migration.archive.ArchiveFile;
import nu.fgv.migration.archive.Inventory;
import nu.fgv.migration.propose.Proposal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Step 6: what each proposal holds and what applying it gave, and what of the archive no rule places, as
 * {@code report.md}, {@code unassigned.tsv} and {@code not-migrated.tsv} in the work folder.
 */
@Component
public class Report {

    private static final Logger log = LoggerFactory.getLogger(Report.class);

    private final MigrationProperties properties;
    private final Inventory inventory;
    private final Rules rules;
    private final Applier applier;
    private final JsonMapper jsonMapper;

    public Report(final MigrationProperties properties, final Inventory inventory, final Rules rules, final Applier applier,
                  final JsonMapper jsonMapper) {
        this.properties = properties;
        this.inventory = inventory;
        this.rules = rules;
        this.applier = applier;
        this.jsonMapper = jsonMapper;
    }

    public void run() throws IOException {
        final StringBuilder out = new StringBuilder("# Content migration\n\n");
        final Path proposals = properties.work("proposals");

        final StringBuilder notMigrated = new StringBuilder("proposal\treason\tpath\n");
        final Map<String, Map<String, Integer>> reasons = new TreeMap<>();

        out.append("## Proposals\n\n| Proposal | App | Groups | Unmatched groups | Records | Files | Not placed | Applied |\n")
                .append("|---|---|---:|---:|---:|---:|---:|---|\n");
        if (Files.isDirectory(proposals)) {
            try (Stream<Path> files = Files.list(proposals)) {
                for (final Path file : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                    final String name = file.getFileName().toString().replaceFirst("\\.json$", "");
                    final Proposal proposal = applier.load(name);
                    final long unmatched = proposal.groups().stream().filter(g -> Boolean.TRUE.equals(g.skip())).count();
                    final Path result = properties.work("results", name + ".json");
                    final String totals = !Files.exists(result) ? "no"
                            : jsonMapper.readTree(result.toFile()).path("totals").toString()
                            + (Files.getLastModifiedTime(result).compareTo(Files.getLastModifiedTime(file)) < 0 ? ", from before this proposal" : "");

                    for (final Proposal.Unplaced unplaced : proposal.unplaced()) {
                        final String reason = reasonGroup(unplaced.why());

                        reasons.computeIfAbsent(name, k -> new TreeMap<>()).merge(reason, 1, Integer::sum);
                        notMigrated.append(name).append('\t').append(unplaced.why().replace('\t', ' ')).append('\t').append(unplaced.path()).append('\n');
                    }
                    // What the application refused when the proposal was applied
                    if (Files.exists(result)) {
                        Map<String, List<String>> recordFiles = null;

                        for (final JsonNode item : jsonMapper.readTree(result.toFile()).path("items")) {
                            if ("FAILED".equals(item.path("outcome").asString())) {
                                final String message = item.path("message").asString("").replace('\t', ' ');
                                final String sourceKey = item.path("sourceKey").asString();

                                if (recordFiles == null) {
                                    recordFiles = recordFiles(proposal);
                                }
                                // Every file of the record is lost with it, so each is listed for a person to add
                                final List<String> paths = recordFiles.getOrDefault(sourceKey, List.of(sourceKey));

                                reasons.computeIfAbsent(name, k -> new TreeMap<>()).merge("failed on apply: " + failureGroup(message), paths.size(), Integer::sum);
                                paths.forEach(path -> notMigrated.append(name).append("\tfailed on apply: ").append(message).append('\t')
                                        .append(path).append('\n'));
                            }
                        }
                    }
                    out.append("| %s | %s | %d | %d | %d | %d | %d | %s |\n".formatted(name, proposal.app(), proposal.groups().size(),
                            unmatched, proposal.recordCount(), proposal.files().size(), proposal.unplaced().size(), totals));
                }
            }
        }

        out.append("\n## Not migrated\n\nFiles a proposal saw and left out, and the files of records the application refused on apply, with why; each is listed in not-migrated.tsv ")
                .append("with its full reason. They are for a person to add by hand, or to leave out.\n\n");
        if (reasons.isEmpty()) {
            out.append("None.\n");
        } else {
            out.append("| Proposal | Files | Why |\n|---|---:|---|\n");
            reasons.forEach((proposal, byReason) -> byReason.forEach((reason, count) ->
                    out.append("| %s | %d | %s |\n".formatted(proposal, count, reason))));
        }

        final Map<String, long[]> unassigned = new TreeMap<>();
        final StringBuilder tsv = new StringBuilder("path\tsize\n");
        final List<ArchiveFile> files = inventory.load();

        for (final ArchiveFile file : files) {
            if (rules.place(file.path(), (target, kind) -> true).isEmpty()) {
                final String[] parts = file.path().split("/");
                final String key = parts.length > 2 ? (file.spexFolder().isEmpty() ? parts[0] : "<spex>") + "/" + parts[1] : parts[0];

                unassigned.computeIfAbsent(key, k -> new long[2])[0]++;
                unassigned.get(key)[1] += file.size();
                tsv.append(file.path()).append('\t').append(file.size()).append('\n');
            }
        }
        final long count = unassigned.values().stream().mapToLong(n -> n[0]).sum();

        out.append("\n## Archive files no rule places\n\n");
        if (count == 0) {
            out.append("None of the %d files in the inventory.\n".formatted(files.size()));
        } else {
            out.append("%d of the %d files in the inventory. ".formatted(count, files.size()))
                    .append("Each is listed in unassigned.tsv; add a rule to folders.tsv (target `skip` to leave it out).\n\n")
                    .append("| Folder | Files | MB |\n|---|---:|---:|\n");
            unassigned.forEach((folder, n) -> out.append("| %s | %d | %d |\n".formatted(folder, n[0], n[1] / 1_000_000)));
        }
        Files.writeString(properties.work("report.md"), out, StandardCharsets.UTF_8);
        Files.writeString(properties.work("unassigned.tsv"), tsv, StandardCharsets.UTF_8);
        Files.writeString(properties.work("not-migrated.tsv"), notMigrated, StandardCharsets.UTF_8);
        log.info("Wrote {}", properties.work("report.md"));
    }

    /**
     * The files each record of a proposal sends, by its source key: their paths (archive-relative, or {@code work:…}),
     * found wherever the record refers to a file ({@code {sha256, name}}). A record that sends no file is not listed.
     */
    static Map<String, List<String>> recordFiles(final Proposal proposal) {
        final Map<String, List<String>> byKey = new HashMap<>();

        for (final Proposal.Group group : proposal.groups()) {
            for (final List<Map<String, Object>> records : group.records().values()) {
                for (final Map<String, Object> record : records) {
                    if (record.get("sourceKey") instanceof String sourceKey) {
                        final Set<String> paths = new LinkedHashSet<>();

                        collectFiles(record, proposal.files(), paths);
                        if (!paths.isEmpty()) {
                            byKey.put(sourceKey, List.copyOf(paths));
                        }
                    }
                }
            }
        }
        return byKey;
    }

    private static void collectFiles(final Object value, final Map<String, String> files, final Set<String> paths) {
        if (value instanceof Map<?, ?> map) {
            if (map.get("sha256") instanceof String sha256 && files.containsKey(sha256)) {
                paths.add(files.get(sha256));
            }
            map.values().forEach(v -> collectFiles(v, files, paths));
        } else if (value instanceof List<?> list) {
            list.forEach(v -> collectFiles(v, files, paths));
        }
    }

    /** An application's message without the file it names: "Filtypen tillåts inte i arkivet: x.mid (application/x-sibelius)." */
    static String failureGroup(final String message) {
        return reasonGroup(message.replaceFirst(":\\s+[^:]+?\\s+\\(([^()]+)\\)\\.?$", " ($1)"));
    }

    /**
     * The part of a reason that is the same for every file it names: a count (only 2 photos, track number 3) as N, but
     * not a year or a catalogue number (2012 Bröderna Lumière, SCLP 01, CSCD 006-007).
     */
    static String reasonGroup(final String why) {
        return why.replaceAll("(?<![A-ZÅÄÖ] )(?<![\\d-])\\b\\d{1,3}\\b(?![\\d-])", "N");
    }

}
