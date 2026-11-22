package nu.fgv.migration.apps;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The kinds each application keeps, with their aliases, read once per run: the proposals name kinds the way the
 * applications will recognise them, and fall back to a rule's kind for a folder that names none. What an application
 * answers is kept in the work folder's {@code kinds/}, and used when it cannot be reached (for {@code coverage}).
 */
@Component
public class Kinds {

    /** A kind's Swedish name and every spelling it is known by, as keys. */
    public record Kind(String name, List<String> keys) {
    }

    private static final Map<String, String[]> QUERIES = Map.of(
            "spexipedia.poster", new String[]{"spexipedia", ""},
            "spexipedia.scenography", new String[]{"spexipedia", "{ kinds(type: IMAGE, use: SECTION, sectionId: \"01900000-0000-7000-8000-000000000703\") { nameSv nameEn aliases } }"},
            "spexipedia.characterImage", new String[]{"spexipedia", "{ kinds(type: IMAGE, use: CHARACTER) { nameSv nameEn aliases } }"},
            "spexipedia.pageImage", new String[]{"spexipedia", "{ kinds(type: IMAGE, use: SECTION, sectionId: \"01900000-0000-7000-8000-000000000711\") { nameSv nameEn aliases } }"},
            "archive.document", new String[]{"archive", "{ documentKinds { nameSv nameEn aliases } }"},
            "spexify.album", new String[]{"spexify", "{ albumKinds { nameSv nameEn aliases } }"},
            "spexflix.video", new String[]{"spexflix", "{ videoKinds { nameSv nameEn aliases } }"},
            "spexgram.album", new String[]{"spexgram", "{ albumKinds { nameSv nameEn aliases } }"});

    private static final Logger log = LoggerFactory.getLogger(Kinds.class);

    private final Apps apps;
    private final Path snapshots;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final Map<String, List<Kind>> cache = new HashMap<>();
    private boolean fromSnapshots;

    public Kinds(final Apps apps) {
        this.apps = apps;
        this.snapshots = null;
    }

    @Autowired
    public Kinds(final Apps apps, final MigrationProperties properties) {
        this.apps = apps;
        this.snapshots = properties.work("kinds");
    }

    /** The kind of the target named by the text: equal to a name or an alias, or, for a folder, containing one as words. */
    public Optional<Kind> match(final String target, final String text) {
        final String key = Text.key(text);

        for (final Kind kind : of(target)) {
            if (kind.keys().contains(key)) {
                return Optional.of(kind);
            }
        }
        for (final Kind kind : of(target)) {
            for (final String alias : kind.keys()) {
                if (alias.length() > 2 && (" " + key + " ").contains(" " + alias + " ")) {
                    return Optional.of(kind);
                }
            }
        }
        return Optional.empty();
    }

    public boolean known(final String target, final String text) {
        return match(target, text).isPresent();
    }

    /** Whether the target has kinds of its own in its application (an arrangement's label, for one, is not a kind). */
    public boolean has(final String target) {
        final String[] query = QUERIES.get(target);

        return query != null && !query[1].isEmpty();
    }

    /** Whether some kinds were read from the snapshots, the applications not being reached. */
    public boolean fromSnapshots() {
        return fromSnapshots;
    }

    public synchronized List<Kind> of(final String target) {
        return cache.computeIfAbsent(target, t -> {
            final String[] query = QUERIES.get(t);

            if (query == null || query[1].isEmpty()) {
                return List.of();
            }

            final List<Kind> kinds = new ArrayList<>();

            for (final JsonNode node : answer(t, query).properties().iterator().next().getValue()) {
                final List<String> keys = new ArrayList<>(List.of(Text.key(node.path("nameSv").asString()), Text.key(node.path("nameEn").asString())));

                node.path("aliases").forEach(alias -> keys.add(Text.key(alias.asString())));
                kinds.add(new Kind(node.path("nameSv").asString(), keys));
            }
            return kinds;
        });
    }

    /** The application's answer, kept as a snapshot; the last snapshot when the application cannot be reached. */
    private JsonNode answer(final String target, final String[] query) {
        final Path snapshot = snapshots == null ? null : snapshots.resolve(target + ".json");

        try {
            final JsonNode answer = apps.graphql(query[0], query[1], Map.of());

            if (snapshot != null) {
                Files.createDirectories(snapshots);
                Files.writeString(snapshot, answer.toString());
            }
            return answer;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final RuntimeException e) {
            if (snapshot == null || !Files.exists(snapshot)) {
                throw e;
            }
            log.warn("{} not reached ({}): its kinds as of {}", query[0], e.getMessage(), snapshot);
            fromSnapshots = true;
            try {
                return jsonMapper.readTree(snapshot.toFile());
            } catch (final RuntimeException again) {
                throw e;
            }
        }
    }
}
