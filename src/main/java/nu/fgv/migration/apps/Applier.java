package nu.fgv.migration.apps;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.propose.Proposal;
import nu.fgv.migration.propose.Proposal.Group;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static nu.fgv.migration.propose.Records.of;

/**
 * Step 3 (and 4, as a dry run): sends a proposal through its application's import API. Files first, each once; then
 * batches of whole groups. Safe to run again: the source keys make the applications update instead of duplicate.
 * Writes {@code results/<proposal>.json} and keeps {@code ids/<app>.json} (source key → id) for references from the
 * proposals of other applications.
 */
@Component
public class Applier {

    private static final Logger log = LoggerFactory.getLogger(Applier.class);
    private static final String BATCH = """
            mutation($input: ImportBatchInput!, $dryRun: Boolean!) { importBatch(input: $input, dryRun: $dryRun) {
                created updated unchanged kept failed items { kind sourceKey id outcome message warnings }
            } }""";
    private static final String REF = "ref:";

    private final MigrationProperties properties;
    private final Apps apps;
    private final JsonMapper jsonMapper;
    private final boolean createMissingKinds;

    public Applier(final MigrationProperties properties, final Apps apps, final JsonMapper jsonMapper) {
        this(properties, apps, jsonMapper, true);
    }

    /**
     * @param createMissingKinds whether an application creates a kind a record names that it does not have yet (the
     *                           folder rules and spreadsheets name kinds the applications may not have, such as Turné)
     */
    @org.springframework.beans.factory.annotation.Autowired
    public Applier(final MigrationProperties properties, final Apps apps, final JsonMapper jsonMapper,
                   @org.springframework.beans.factory.annotation.Value("${migration.create-missing-kinds:true}") final boolean createMissingKinds) {
        this.createMissingKinds = createMissingKinds;
        this.properties = properties;
        this.apps = apps;
        this.jsonMapper = jsonMapper;
    }

    public Proposal load(final String name) {
        final Path file = properties.work("proposals", name + ".json");

        if (!Files.exists(file)) {
            throw new IllegalStateException("No proposal " + file + ": run propose first");
        }
        return jsonMapper.readValue(file.toFile(), Proposal.class);
    }

    public void save(final Proposal proposal) throws IOException {
        final Path file = properties.work("proposals", proposal.name() + ".json");

        Files.createDirectories(file.getParent());
        jsonMapper.writer().with(SerializationFeature.INDENT_OUTPUT).writeValue(file.toFile(), proposal);
        log.info("Wrote {}: {} records in {} groups, {} files, {} files not placed", file, proposal.recordCount(),
                proposal.groups().size(), proposal.files().size(), proposal.unplaced().size());
    }

    public void apply(final String name, final boolean dryRun) throws IOException {
        final Proposal proposal = load(name);
        final Map<String, String> ids = ids(proposal.app());
        final Map<String, Integer> totals = new TreeMap<>();
        final List<Map<String, Object>> results = new ArrayList<>();
        final Set<String> uploaded = new HashSet<>();
        final List<List<Group>> batches = batches(proposal);
        final Set<String> triedCreated = new HashSet<>();

        log.info("{} {} to {}: {} records in {} batches", dryRun ? "Trying" : "Applying", name, proposal.app(),
                proposal.recordCount(), batches.size());
        for (int b = 0; b < batches.size(); b++) {
            final Map<String, List<Object>> input = new LinkedHashMap<>();

            for (final Group group : batches.get(b)) {
                group.records().forEach((list, records) -> {
                    for (final Map<String, Object> record : records) {
                        if (Boolean.TRUE.equals(record.get("_skip"))) {
                            continue;
                        }

                        final List<String> missing = new ArrayList<>();
                        final Object sent = resolve(record, missing);

                        if (missing.isEmpty()) {
                            input.computeIfAbsent(list, l -> new ArrayList<>()).add(sent);
                        } else {
                            results.add(result(list, record, "WAITING", "not applied yet: " + String.join(", ", missing)));
                            totals.merge("waiting", 1, Integer::sum);
                        }
                    }
                });
            }
            if (input.isEmpty()) {
                continue;
            }
            upload(proposal, input, uploaded);

            final Map<String, Object> variables = new LinkedHashMap<>();

            final Map<String, Object> batch = new LinkedHashMap<>(input);

            batch.put("createMissingKinds", createMissingKinds);
            variables.put("input", batch);
            variables.put("dryRun", dryRun);

            final JsonNode result = apps.graphql(proposal.app(), BATCH, variables).path("importBatch");
            final Map<String, Map<String, Object>> sentByKey = new HashMap<>();

            batches.get(b).forEach(group -> group.records().values().forEach(records ->
                    records.forEach(r -> sentByKey.put(String.valueOf(r.get("sourceKey")), r))));
            for (final JsonNode item : result.path("items")) {
                final String sourceKey = item.path("sourceKey").asString();
                final Optional<String> earlier = dryRun && "FAILED".equals(item.path("outcome").asString())
                        ? createdEarlier(sentByKey.get(sourceKey), triedCreated) : Optional.empty();

                if (earlier.isPresent()) {
                    // A dry run keeps nothing, so a record of a group cut over two batches cannot find its parent from
                    // the earlier batch; an apply does
                    totals.merge("untried", 1, Integer::sum);
                    results.add(of("kind", item.path("kind").asString(), "sourceKey", sourceKey, "outcome", "UNTRIED",
                            "message", "not tried: it refers to " + earlier.get() + ", which this dry run created in an earlier batch and did not keep"));
                    continue;
                }

                final String outcome = item.path("outcome").asString();

                if (dryRun && "CREATED".equals(outcome)) {
                    triedCreated.add(sourceKey);
                }
                totals.merge(outcome.toLowerCase(java.util.Locale.ROOT), 1, Integer::sum);
                if (!dryRun && !item.path("id").isNull() && !"FAILED".equals(outcome)) {
                    ids.put(item.path("sourceKey").asString(), item.path("id").asString());
                }
                if (!"UNCHANGED".equals(outcome) || item.path("warnings").size() > 0) {
                    results.add(jsonMapper.convertValue(item, new TypeReference<Map<String, Object>>() {
                    }));
                }
            }
            log.info("Batch {} of {}: {}", b + 1, batches.size(), totals);
            if (!dryRun) {
                saveIds(proposal.app(), ids);
            }
        }

        final Path out = properties.work("results", name + (dryRun ? "-dry-run" : "") + ".json");

        Files.createDirectories(out.getParent());
        jsonMapper.writer().with(SerializationFeature.INDENT_OUTPUT).writeValue(out.toFile(),
                Map.of("proposal", name, "app", proposal.app(), "dryRun", dryRun, "totals", totals, "items", results));
        log.info("{}: {}; details in {}", name, totals, out);
    }

    /** The first source key the record refers to (parentSourceKey, albumSourceKey …) that a dry run created in an earlier batch. */
    static Optional<String> createdEarlier(final @Nullable Map<String, Object> record, final Set<String> created) {
        if (record == null) {
            return Optional.empty();
        }
        return record.entrySet().stream()
                .filter(e -> e.getKey().endsWith("SourceKey") && !e.getKey().startsWith("_") && e.getValue() instanceof String)
                .map(e -> (String) e.getValue()).filter(created::contains).findFirst();
    }

    public int forget(final String app, final String sourcePrefix) {
        final int removed = apps.graphql(app, "mutation($p: String!) { importForget(sourcePrefix: $p) }", Map.of("p", sourcePrefix))
                .path("importForget").asInt();
        final Map<String, String> ids = ids(app);

        ids.keySet().removeIf(key -> key.startsWith(sourcePrefix));
        saveIds(app, ids);
        return removed;
    }

    /** Whole groups per batch, up to the batch size; a group larger than that goes alone. */
    private List<List<Group>> batches(final Proposal proposal) {
        final List<List<Group>> batches = new ArrayList<>();
        List<Group> current = new ArrayList<>();
        int size = 0;

        for (final Group whole : proposal.groups()) {
            if (Boolean.TRUE.equals(whole.skip())) {
                continue;
            }
            for (final Group group : split(whole)) {
            final int n = group.records().values().stream().mapToInt(List::size).sum();

            if (size > 0 && size + n > properties.batchSize()) {
                batches.add(current);
                current = new ArrayList<>();
                size = 0;
            }
            current.add(group);
            size += n;
            }
        }
        if (!current.isEmpty()) {
            batches.add(current);
        }
        return batches;
    }

    /** A group larger than the batch size, cut into parts of at most that size; the lists keep their order, so a record's parents come first. */
    private List<Group> split(final Group group) {
        final int max = properties.batchSize();

        if (group.records().values().stream().mapToInt(List::size).sum() <= max) {
            return List.of(group);
        }

        final List<Group> parts = new ArrayList<>();
        Map<String, List<Map<String, Object>>> part = new LinkedHashMap<>();
        int size = 0;

        for (final Map.Entry<String, List<Map<String, Object>>> entry : group.records().entrySet()) {
            for (final Map<String, Object> record : entry.getValue()) {
                if (size == max) {
                    parts.add(new Group(group.key(), group.match(), group.skip(), part));
                    part = new LinkedHashMap<>();
                    size = 0;
                }
                part.computeIfAbsent(entry.getKey(), l -> new ArrayList<>()).add(record);
                size++;
            }
        }
        if (size > 0) {
            parts.add(new Group(group.key(), group.match(), group.skip(), part));
        }
        return parts;
    }

    /** The record without notes, with references to other applications' records replaced by their ids. */
    private Object resolve(final Object value, final List<String> missing) {
        if (value instanceof Map<?, ?> map) {
            final Map<String, Object> out = new LinkedHashMap<>();

            map.forEach((key, v) -> {
                if (!String.valueOf(key).startsWith("_")) {
                    out.put(String.valueOf(key), resolve(v, missing));
                }
            });
            return out;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(v -> resolve(v, missing)).toList();
        }
        if (value instanceof String text && text.startsWith(REF)) {
            final String[] parts = text.substring(REF.length()).split(":", 2);
            final Optional<String> id = Optional.ofNullable(ids(parts[0]).get(parts[1]));

            if (id.isEmpty()) {
                missing.add(text);
            }
            return id.orElse(null);
        }
        return value;
    }

    private void upload(final Proposal proposal, final Object input, final Set<String> uploaded) throws IOException {
        final Set<String> needed = new HashSet<>();

        collectFiles(input, needed);
        needed.removeAll(uploaded);
        for (final String sha : needed) {
            final String path = proposal.files().get(sha);

            if (path == null) {
                throw new IllegalStateException("The proposal names no file for " + sha);
            }
            apps.upload(proposal.app(), sha, properties.source(path));
            uploaded.add(sha);
        }
        if (!needed.isEmpty()) {
            log.info("Uploaded or found {} files", needed.size());
        }
    }

    private static void collectFiles(final Object value, final Set<String> into) {
        if (value instanceof Map<?, ?> map) {
            if (map.get("sha256") instanceof String sha) {
                into.add(sha);
            }
            map.values().forEach(v -> collectFiles(v, into));
        } else if (value instanceof List<?> list) {
            list.forEach(v -> collectFiles(v, into));
        }
    }

    private static Map<String, Object> result(final String list, final Map<String, Object> record, final String outcome, final String message) {
        final Map<String, Object> map = new LinkedHashMap<>();

        map.put("kind", list);
        map.put("sourceKey", record.get("sourceKey"));
        map.put("outcome", outcome);
        map.put("message", message);
        return map;
    }

    private final Map<String, Map<String, String>> idCache = new java.util.HashMap<>();

    private Map<String, String> ids(final String app) {
        return idCache.computeIfAbsent(app, a -> {
            final Path file = properties.work("ids", a + ".json");

            return Files.exists(file) ? new TreeMap<>(jsonMapper.readValue(file.toFile(), new TypeReference<Map<String, String>>() {
            })) : new TreeMap<>();
        });
    }

    private void saveIds(final String app, final Map<String, String> ids) {
        final Path file = properties.work("ids", app + ".json");

        try {
            Files.createDirectories(file.getParent());
        } catch (final IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        jsonMapper.writer().with(SerializationFeature.INDENT_OUTPUT).writeValue(file.toFile(), ids);
    }
}
