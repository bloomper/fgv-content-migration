package nu.fgv.migration.propose;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Rules;
import nu.fgv.migration.apps.SpexCatalog;
import nu.fgv.migration.propose.ArchivePlacer.Placed;
import nu.fgv.migration.propose.NumberMatcher.NumberMatch;
import nu.fgv.migration.propose.Proposal.Group;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static nu.fgv.migration.propose.Records.of;

/**
 * Spexify, Spexflix and Spexgram from the archive (content-import.md, 6.2, steps 5–7): an album or a collection per
 * folder of files, of the kind its rule or folder name gives, for the spex of the folder.
 */
@Component
public class MediaProposers {

    /** The kind a folder falls back to when its name says nothing; such a folder with fewer files than this is not an album. */
    static final String OTHER = "Övrigt";
    static final int MIN_OTHER_ALBUM = 3;

    private final ArchivePlacer placer;
    private final SpexData spexData;
    private final Rules rules;
    private final MigrationProperties properties;

    public MediaProposers(final ArchivePlacer placer, final SpexData spexData, final Rules rules, final MigrationProperties properties) {
        this.placer = placer;
        this.spexData = spexData;
        this.rules = rules;
        this.properties = properties;
    }

    /** Albums of a folder of recordings each, tracks matched to numbers; the first cover of the spex on its main album. */
    public Proposal spexify() {
        final Proposal.Builder proposal = Proposal.builder("spexify", "spexify", "albums", "tracks");
        final Map<String, Map<String, Object>> albums = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> covers = new LinkedHashMap<>();
        final List<Placed> placed = placer.place("spexify", Set.of("spexify.album", "spexify.cover"));

        for (final Placed cover : placed) {
            if (cover.placement().is("spexify.cover") && "image".equals(rules.mediaType(cover.file().path()))) {
                covers.putIfAbsent(cover.groupKey(), proposal.file(cover.file().sha256(), cover.file().path(), cover.file().name()));
            }
        }
        // A folder is one album. Which of its recordings are tracks is only clear when the file names say so
        final Map<String, List<Placed>> folders = new LinkedHashMap<>();

        for (final Placed file : placed) {
            if (file.placement().is("spexify.cover")) {
                continue;
            }
            if (!"audio".equals(rules.mediaType(file.file().path()))) {
                proposal.unplaced(file.file().path(), "not a recording");
                continue;
            }
            folders.computeIfAbsent(file.file().folder(), key -> new ArrayList<>()).add(file);
        }
        for (final List<Placed> files : folders.values()) {
            final Map<Placed, Integer> tracks = tracks(proposal, files);

            if (!tracks.isEmpty() && tooSmall(tracks.keySet().iterator().next().kind(), tracks.size())) {
                tracks.keySet().forEach(f -> proposal.unplaced(f.file().path(), tooSmallWhy(tracks.size(), tracks.size() == 1 ? "recording" : "recordings")));
                continue;
            }
            for (final Map.Entry<Placed, Integer> entry : tracks.entrySet()) {
                final Placed file = entry.getKey();
                final Group group = proposal.group(file.groupKey(), file.matchNote());
                final String albumKey = "archive:" + file.file().folder();
                final Map<String, Object> album = albums.computeIfAbsent(albumKey, key -> {
                    final Map<String, Object> record = proposal.add(group, "albums", of("sourceKey", key,
                            "spexIds", ids(file), "kind", file.kind(), "title", title(file),
                            "year", year(file)));

                    if (file.file().primary() && covers.containsKey(file.groupKey())) {
                        record.put("cover", covers.remove(file.groupKey()));
                    }
                    return record;
                });
                final Map.Entry<Integer, String> name = NumberMatcher.split(base(file));
                final Optional<NumberMatch> number = new NumberMatcher(spexData.numbers(file.spexKey()), properties.matchThreshold())
                        .match(base(file), Rules.parentName(file.file().path()));
                final Map<String, Object> track = of("sourceKey", "archive:" + file.file().path(), "albumSourceKey", album.get("sourceKey"),
                        "trackNumber", entry.getValue(),
                        "title", number.map(n -> n.number().title()).filter(t -> !t.isBlank())
                                .orElse(name.getValue().isBlank() ? base(file) : name.getValue()),
                        "numberId", number.map(n -> SpexData.numberRef(file.spexKey(), n.number())).orElse(null),
                        "file", proposal.file(file.file().sha256(), file.file().path(), file.file().name()));

                number.ifPresent(n -> track.put("_match", n.note()));
                proposal.add(group, "tracks", track);
            }
        }
        return proposal.build();
    }

    /** Whether a folder of the kind and size is too small to be an album: a few stray files of no kind that anyone named. */
    private static boolean tooSmall(final String kind, final int files) {
        return OTHER.equalsIgnoreCase(kind) && files < MIN_OTHER_ALBUM;
    }

    private static String tooSmallWhy(final int files, final String what) {
        return "not migrated: a folder of kind %s with only %d %s is too small to be an album. Add it by hand".formatted(OTHER, files, what);
    }

    /** The file's name without the spex it starts with. */
    private static String base(final Placed file) {
        return NumberMatcher.withoutSpex(file.file().baseName(), file.spexKey());
    }

    /**
     * The recordings of one folder that become tracks, with their track numbers, in order. Only what is clear is
     * migrated; the rest is reported (with the reason) as not migrated, for a person to add:
     * <ul>
     * <li>every file numbered ({@code 6. NelSång.mp3}): all are tracks, by their numbers; a number two files share is
     * ambiguous, and the one with the longer name is left out;</li>
     * <li>some numbered, some not (takes, masters, rehearsals mixed with the finished recording): the numbered files
     * only;</li>
     * <li>none numbered (a record's files named after their songs): all are tracks, numbered 1, 2, … in the order of
     * the spreadsheet's numbers they match, the rest after them by name.</li>
     * </ul>
     */
    private Map<Placed, Integer> tracks(final Proposal.Builder proposal, final List<Placed> files) {
        final Map<Placed, Integer> tracks = new LinkedHashMap<>();
        final List<Placed> numbered = files.stream().filter(f -> NumberMatcher.split(base(f)).getKey() >= 0).toList();

        if (numbered.isEmpty()) {
            final Map<Placed, Integer> order = new LinkedHashMap<>();

            files.stream().sorted(java.util.Comparator
                            .comparing((Placed f) -> new NumberMatcher(spexData.numbers(f.spexKey()), properties.matchThreshold())
                                    .match(base(f), Rules.parentName(f.file().path()))
                                    .map(m -> m.number().position() == null ? Integer.MAX_VALUE : m.number().position()).orElse(Integer.MAX_VALUE))
                            .thenComparing(f -> base(f)))
                    .forEach(f -> order.put(f, order.size() + 1));
            return order;
        }

        final Set<Integer> taken = new java.util.HashSet<>();

        // Shortest name first: of two files with one number, the plain one ("2. Finalen") is the song, "2. Finalen (annan tagning)" a variant
        final List<Placed> ordered = files.stream().sorted(java.util.Comparator
                .comparing((Placed f) -> base(f).length()).thenComparing(f -> f.file().path())).toList();

        for (final Placed file : ordered) {
            final int number = NumberMatcher.split(base(file)).getKey();

            if (number < 0) {
                proposal.unplaced(file.file().path(), "not migrated: its folder mixes %d numbered and %d unnumbered recordings (takes, masters, "
                        .formatted(numbered.size(), files.size() - numbered.size()) + "rehearsals?); only the numbered ones are tracks. Add it by hand");
            } else if (!taken.add(number)) {
                proposal.unplaced(file.file().path(), "not migrated: another recording in its folder has the same track number " + number
                        + ". Add it by hand");
            } else {
                tracks.put(file, number);
            }
        }
        return tracks.entrySet().stream().sorted(Map.Entry.comparingByValue())
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));
    }

    /** A video per file; the files of one folder that hold several (acts, parts) also make a collection. */
    public Proposal spexflix() {
        final Proposal.Builder proposal = Proposal.builder("spexflix", "spexflix", "videos", "collections");
        final Map<String, List<Placed>> byFolder = new LinkedHashMap<>();

        for (final Placed file : placer.place("spexflix", Set.of("spexflix.video"))) {
            if ("video".equals(rules.mediaType(file.file().path()))) {
                byFolder.computeIfAbsent(file.file().folder(), f -> new ArrayList<>()).add(file);
            } else {
                proposal.unplaced(file.file().path(), "not a video");
            }
        }
        byFolder.forEach((folder, files) -> {
            final Placed first = files.getFirst();
            final Group group = proposal.group(first.groupKey(), first.matchNote());
            final List<String> keys = new ArrayList<>();

            files.sort(java.util.Comparator.comparing(p -> p.file().name()));
            for (final Placed file : files) {
                final String key = "archive:" + file.file().path();

                keys.add(key);
                proposal.add(group, "videos", of("sourceKey", key, "spexIds", ids(file), "kind", file.kind(),
                        "title", files.size() > 1 ? title(file) + " – " + file.file().baseName() : title(file),
                        "year", year(file), "file", proposal.file(file.file().sha256(), file.file().path(), file.file().name())));
            }
            if (files.size() > 1) {
                proposal.add(group, "collections", of("sourceKey", "archive:" + folder,
                        "title", title(first) + " – " + first.kind(), "videoSourceKeys", keys));
            }
        });
        return proposal.build();
    }

    /** An album per folder of photos and videos. */
    public Proposal spexgram() {
        final Proposal.Builder proposal = Proposal.builder("spexgram", "spexgram", "albums", "items");
        final Map<String, Map<String, Object>> albums = new LinkedHashMap<>();
        final Map<String, List<Placed>> folders = new LinkedHashMap<>();

        for (final Placed file : placer.place("spexgram", Set.of("spexgram.album"))) {
            final String type = rules.mediaType(file.file().path());

            if (!Set.of("image", "photo", "video").contains(type)) {
                proposal.unplaced(file.file().path(), "not a photo or a video");
                continue;
            }
            folders.computeIfAbsent(file.file().folder(), key -> new ArrayList<>()).add(file);
        }
        for (final List<Placed> files : folders.values()) {
            if (tooSmall(files.getFirst().kind(), files.size())) {
                files.forEach(f -> proposal.unplaced(f.file().path(), tooSmallWhy(files.size(), files.size() == 1 ? "photo or video" : "photos and videos")));
                continue;
            }
            for (final Placed file : files) {
                final Group group = proposal.group(file.groupKey(), file.matchNote());
                final String albumKey = "archive:" + file.file().folder();
                final String folder = Rules.parentName(file.file().path());

                albums.computeIfAbsent(albumKey, key -> proposal.add(group, "albums", of("sourceKey", key, "spexIds", ids(file),
                        "kind", file.kind(),
                        "title", folder.toLowerCase(java.util.Locale.ROOT).startsWith("primär ") ? title(file) : title(file) + " – " + folder)));
                proposal.add(group, "items", of("sourceKey", "archive:" + file.file().path(), "albumSourceKey", albumKey,
                        "file", proposal.file(file.file().sha256(), file.file().path(), file.file().name())));
            }
        }
        return proposal.build();
    }

    private static List<String> ids(final Placed file) {
        return file.spexId().map(id -> List.of(id.toString())).orElse(List.of());
    }

    /** The spex's title and year, e.g. "Montgomery 1987"; the folder's name for a spex Spexipedia does not have. */
    private static String title(final Placed file) {
        return file.spex().spex().map(s -> s.title() + " " + s.year()).orElse(file.spexKey());
    }

    private static Integer year(final Placed file) {
        return file.spex().spex().map(SpexCatalog.Spex::year).map(Integer::valueOf).orElse(null);
    }
}
