package nu.fgv.migration;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.util.Map;

/**
 * Where the archive and the work folder are, how to get a token, and where the applications' APIs answer.
 *
 * @param apps base address of each application's API by name: spexipedia, archive, spexify, spexflix, spexgram
 */
@ConfigurationProperties("migration")
public record MigrationProperties(Path archiveRoot, Path workRoot, String tokenUrl, String clientId, String clientSecret,
                                  Map<String, String> apps, String wikiApiUrl, double matchThreshold, int batchSize) {

    public Path work(final String first, final String... more) {
        return workRoot.resolve(Path.of(first, more));
    }

    /**
     * A file a proposal refers to: relative to the archive, or to the work folder when it starts with {@code work:}.
     */
    public Path source(final String path) {
        return path.startsWith("work:") ? workRoot.resolve(path.substring(5)) : archiveFile(path);
    }

    /**
     * A file of the archive by the inventory's path. The inventory spells every path NFC; a disk that was copied from a
     * Mac may spell its names NFD (a + combining diaeresis), so a path that is not there as written is looked up by
     * comparing the names in each folder as NFC.
     */
    public Path archiveFile(final String path) {
        final Path direct = archiveRoot.resolve(path);

        if (Files.exists(direct)) {
            return direct;
        }

        Path current = archiveRoot;

        for (final String name : path.split("/")) {
            Path next = current.resolve(name);

            if (!Files.exists(next)) {
                final String wanted = Text.nfc(name);

                try (Stream<Path> children = Files.list(current)) {
                    next = children.filter(child -> Text.nfc(child.getFileName().toString()).equals(wanted)).findFirst().orElse(null);
                } catch (final IOException e) {
                    next = null;
                }
                if (next == null) {
                    return direct;
                }
            }
            current = next;
        }
        return current;
    }
}
