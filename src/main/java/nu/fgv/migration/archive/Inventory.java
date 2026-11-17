package nu.fgv.migration.archive;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Step 1: walks the archive and writes {@code inventory.tsv} (SHA-256, size, modified, path). A file whose size and
 * time are unchanged since the last run keeps its hash, so a second run takes minutes rather than hours.
 */
@Component
public class Inventory {

    private static final Logger log = LoggerFactory.getLogger(Inventory.class);

    private final MigrationProperties properties;

    public Inventory(final MigrationProperties properties) {
        this.properties = properties;
    }

    public void run() throws IOException {
        final Path root = properties.archiveRoot();
        final Path out = properties.work("inventory.tsv");
        final Map<String, ArchiveFile> previous = new HashMap<>();

        if (Files.exists(out)) {
            load().forEach(file -> previous.put(file.path(), file));
        }
        Files.createDirectories(out.getParent());

        final List<Path> paths;

        try (Stream<Path> walk = Files.walk(root)) {
            paths = walk.filter(Files::isRegularFile).sorted().toList();
        }
        log.info("{} files in {}", paths.size(), root);

        final Path temp = out.resolveSibling("inventory.tsv.part");
        long bytes = 0;
        int hashed = 0;

        try (BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
            for (int i = 0; i < paths.size(); i++) {
                final Path file = paths.get(i);
                final String path = Text.nfc(root.relativize(file).toString().replace('\\', '/'));
                final long size = Files.size(file);
                final long modified = Files.getLastModifiedTime(file).toMillis();
                final ArchiveFile known = previous.get(path);
                final String sha;

                if (known != null && known.size() == size && known.modified() == modified) {
                    sha = known.sha256();
                } else {
                    sha = sha256(file);
                    hashed++;
                    bytes += size;
                }
                writer.write(sha + "\t" + size + "\t" + modified + "\t" + path + "\n");
                if ((i + 1) % 1000 == 0) {
                    log.info("{} of {} files, {} hashed ({} GB)", i + 1, paths.size(), hashed, bytes / 1_000_000_000);
                }
            }
        }
        Files.move(temp, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        log.info("Wrote {}: {} files, {} hashed now", out, paths.size(), hashed);
    }

    /** The last inventory, primary files first, then by path. */
    public List<ArchiveFile> load() {
        final Path in = properties.work("inventory.tsv");

        if (!Files.exists(in)) {
            throw new IllegalStateException("No inventory yet: run inventory first");
        }

        final List<ArchiveFile> files = new ArrayList<>();

        try (Stream<String> lines = Files.lines(in, StandardCharsets.UTF_8)) {
            lines.filter(line -> !line.isBlank()).forEach(line -> {
                final String[] f = line.split("\t", 4);

                files.add(new ArchiveFile(f[0], Long.parseLong(f[1]), Long.parseLong(f[2]), f[3]));
            });
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        files.sort(Comparator.comparing((ArchiveFile file) -> !file.primary()).thenComparing(ArchiveFile::path));
        return files;
    }

    public static String sha256(final Path file) throws IOException {
        final MessageDigest digest;

        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            final byte[] buffer = new byte[1 << 20];
            int n;

            while ((n = in.read(buffer)) > 0) {
                digest.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
