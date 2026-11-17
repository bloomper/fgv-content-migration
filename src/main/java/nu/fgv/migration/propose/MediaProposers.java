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
        for (final Placed file : placed) {
            if (file.placement().is("spexify.cover")) {
                continue;
            }
            if (!"audio".equals(rules.mediaType(file.file().path()))) {
                proposal.unplaced(file.file().path(), "not a recording");
                continue;
            }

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
            final Map.Entry<Integer, String> name = NumberMatcher.split(file.file().baseName());
            final Optional<NumberMatch> number = new NumberMatcher(spexData.numbers(file.spexKey()), properties.matchThreshold())
                    .match(file.file().baseName(), Rules.parentName(file.file().path()));
            final Map<String, Object> track = of("sourceKey", "archive:" + file.file().path(), "albumSourceKey", album.get("sourceKey"),
                    "trackNumber", name.getKey() >= 0 ? name.getKey() : null,
                    "title", number.map(n -> n.number().title()).filter(t -> !t.isBlank())
                            .orElse(name.getValue().isBlank() ? file.file().baseName() : name.getValue()),
                    "numberId", number.map(n -> SpexData.numberRef(file.spexKey(), n.number())).orElse(null),
                    "file", proposal.file(file.file().sha256(), file.file().path(), file.file().name()));

            number.ifPresent(n -> track.put("_match", n.note()));
            proposal.add(group, "tracks", track);
        }
        return proposal.build();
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

        for (final Placed file : placer.place("spexgram", Set.of("spexgram.album"))) {
            final String type = rules.mediaType(file.file().path());

            if (!Set.of("image", "photo", "video").contains(type)) {
                proposal.unplaced(file.file().path(), "not a photo or a video");
                continue;
            }

            final Group group = proposal.group(file.groupKey(), file.matchNote());
            final String albumKey = "archive:" + file.file().folder();
            final String folder = Rules.parentName(file.file().path());

            albums.computeIfAbsent(albumKey, key -> proposal.add(group, "albums", of("sourceKey", key, "spexIds", ids(file),
                    "kind", file.kind(),
                    "title", folder.toLowerCase(java.util.Locale.ROOT).startsWith("primär ") ? title(file) : title(file) + " – " + folder)));
            proposal.add(group, "items", of("sourceKey", "archive:" + file.file().path(), "albumSourceKey", albumKey,
                    "file", proposal.file(file.file().sha256(), file.file().path(), file.file().name())));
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
