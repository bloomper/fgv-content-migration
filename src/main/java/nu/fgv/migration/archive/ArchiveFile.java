package nu.fgv.migration.archive;

import java.util.Locale;

/**
 * A file of the archive, as the inventory found it.
 *
 * @param path relative to the archive's root, with {@code /}, in Unicode NFC
 */
public record ArchiveFile(String sha256, long size, long modified, String path) {

    /** The spex folder the file is in ({@code <year> <title>}), or empty. */
    public String spexFolder() {
        final int slash = path.indexOf('/');
        final String first = slash < 0 ? "" : path.substring(0, slash);

        return first.matches("(19|20)\\d\\d .+") ? first : "";
    }

    public String name() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** The name without its extension. */
    public String baseName() {
        final String name = name();
        final int dot = name.lastIndexOf('.');

        return dot > 0 ? name.substring(0, dot) : name;
    }

    public String folder() {
        final int slash = path.lastIndexOf('/');

        return slash < 0 ? "" : path.substring(0, slash);
    }

    /** Whether the file is in a {@code Primär …} folder: the chosen material, preferred over copies elsewhere. */
    public boolean primary() {
        return path.toLowerCase(Locale.ROOT).contains("/primär ");
    }
}
