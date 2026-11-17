package nu.fgv.migration.apps;

import nu.fgv.migration.Text;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The kinds each application keeps, with their aliases, read once per run: the proposals name kinds the way the
 * applications will recognise them, and fall back to a rule's kind for a folder that names none.
 */
@Component
public class Kinds {

    /** A kind's Swedish name and every spelling it is known by, as keys. */
    public record Kind(String name, List<String> keys) {
    }

    private static final Map<String, String[]> QUERIES = Map.of(
            "spexipedia.poster", new String[]{"spexipedia", ""},
            "spexipedia.scenography", new String[]{"spexipedia", "{ kinds(type: IMAGE, use: SCENOGRAPHY) { nameSv nameEn aliases } }"},
            "spexipedia.characterImage", new String[]{"spexipedia", "{ kinds(type: IMAGE, use: CHARACTER) { nameSv nameEn aliases } }"},
            "spexipedia.pageImage", new String[]{"spexipedia", "{ kinds(type: IMAGE, use: PAGE) { nameSv nameEn aliases } }"},
            "archive.document", new String[]{"archive", "{ documentKinds { nameSv nameEn aliases } }"},
            "spexify.album", new String[]{"spexify", "{ albumKinds { nameSv nameEn aliases } }"},
            "spexflix.video", new String[]{"spexflix", "{ videoKinds { nameSv nameEn aliases } }"},
            "spexgram.album", new String[]{"spexgram", "{ albumKinds { nameSv nameEn aliases } }"});

    private final Apps apps;
    private final Map<String, List<Kind>> cache = new HashMap<>();

    public Kinds(final Apps apps) {
        this.apps = apps;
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

    public synchronized List<Kind> of(final String target) {
        return cache.computeIfAbsent(target, t -> {
            final String[] query = QUERIES.get(t);

            if (query == null || query[1].isEmpty()) {
                return List.of();
            }

            final List<Kind> kinds = new ArrayList<>();

            for (final JsonNode node : apps.graphql(query[0], query[1], Map.of()).properties().iterator().next().getValue()) {
                final List<String> keys = new ArrayList<>(List.of(Text.key(node.path("nameSv").asString()), Text.key(node.path("nameEn").asString())));

                node.path("aliases").forEach(alias -> keys.add(Text.key(alias.asString())));
                kinds.add(new Kind(node.path("nameSv").asString(), keys));
            }
            return kinds;
        });
    }
}
