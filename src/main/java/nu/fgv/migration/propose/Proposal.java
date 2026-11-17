package nu.fgv.migration.propose;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A proposal (content-import.md, 6.1): everything one source would import into one application, as a file a person
 * reads and corrects before it is applied. Records are grouped, usually by spex; a group is never split over two
 * batches, so a dry run sees the references inside it. A record or a group with {@code "_skip": true} is not sent;
 * keys starting with {@code _} are notes for people and are never sent. A value {@code ref:<app>:<source key>} is
 * replaced with the id that application gave the record when it was applied.
 *
 * @param app      the application the records go to
 * @param name     the proposal's name, also its file name: {@code proposals/<name>.json}
 * @param lists    the record lists in the order they must be sent, e.g. spex, pages, characters
 * @param files    the files the records refer to: SHA-256 to path (archive-relative, or {@code work:…})
 * @param unplaced files of the source that no record uses, and why
 */
public record Proposal(String app, String name, String generatedAt, List<String> lists, List<Group> groups,
                       Map<String, String> files, List<Unplaced> unplaced) {

    public record Group(String key, Map<String, Object> match, Boolean skip, Map<String, List<Map<String, Object>>> records) {
    }

    public record Unplaced(String path, String why) {
    }

    public static Builder builder(final String app, final String name, final String... lists) {
        return new Builder(app, name, List.of(lists));
    }

    public int recordCount() {
        return groups.stream().mapToInt(group -> group.records().values().stream().mapToInt(List::size).sum()).sum();
    }

    public static final class Builder {

        private final String app;
        private final String name;
        private final List<String> lists;
        private final Map<String, Group> groups = new LinkedHashMap<>();
        private final Map<String, String> files = new TreeMap<>();
        private final List<Unplaced> unplaced = new ArrayList<>();

        private Builder(final String app, final String name, final List<String> lists) {
            this.app = app;
            this.name = name;
            this.lists = lists;
        }

        /** The group, created with the match the first time. */
        public Group group(final String key, final Map<String, Object> match) {
            return groups.computeIfAbsent(key, k -> new Group(k, match, "none".equals(match.get("how")) ? Boolean.TRUE : null, new LinkedHashMap<>()));
        }

        public Map<String, Object> add(final Group group, final String list, final Map<String, Object> record) {
            if (!lists.contains(list)) {
                throw new IllegalArgumentException("No list " + list + " in " + name);
            }
            group.records().computeIfAbsent(list, l -> new ArrayList<>()).add(record);
            return record;
        }

        /** A reference to a file: {@code {sha256, name}}. */
        public Map<String, Object> file(final String sha256, final String path, final String name) {
            files.putIfAbsent(sha256, path);

            final Map<String, Object> ref = new LinkedHashMap<>();

            ref.put("sha256", sha256);
            ref.put("name", name);
            return ref;
        }

        public void unplaced(final String path, final String why) {
            unplaced.add(new Unplaced(path, why));
        }

        public Proposal build() {
            // Lists in their order inside each group, so a person reads them in the order they are sent
            final List<Group> ordered = new ArrayList<>();

            for (final Group group : groups.values()) {
                final Map<String, List<Map<String, Object>>> records = new LinkedHashMap<>();

                lists.forEach(list -> {
                    if (group.records().containsKey(list)) {
                        records.put(list, group.records().get(list));
                    }
                });
                if (!records.isEmpty()) {
                    ordered.add(new Group(group.key(), group.match(), group.skip(), records));
                }
            }
            return new Proposal(app, name, Instant.now().toString(), lists, ordered, files, unplaced);
        }
    }
}
