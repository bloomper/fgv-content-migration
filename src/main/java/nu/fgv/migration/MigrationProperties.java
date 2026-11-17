package nu.fgv.migration;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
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
        return path.startsWith("work:") ? workRoot.resolve(path.substring(5)) : archiveRoot.resolve(path);
    }
}
