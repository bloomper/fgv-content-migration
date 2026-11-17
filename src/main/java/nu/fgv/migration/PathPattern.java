package nu.fgv.migration;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A pattern for paths in the archive: {@code *} is any text within a folder name, {@code **} any number of folders,
 * {@code <spex>} a spex folder ({@code <year> <title>}), {@code {kind}} one folder name that is captured, and
 * {@code {kind:A|B}} one of the names given. Case and Unicode normalisation do not matter.
 */
public final class PathPattern {

    public record Match(Matcher matcher) {

        public Optional<String> group(final String name) {
            try {
                return Optional.ofNullable(matcher.group(name));
            } catch (final IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }

    private final String source;
    private final Pattern regex;
    private final boolean listsKinds;

    private PathPattern(final String source, final Pattern regex, final boolean listsKinds) {
        this.source = source;
        this.regex = regex;
        this.listsKinds = listsKinds;
    }

    /** Whether the pattern names the kinds it accepts, {@code {kind:A|B}}, so they need no other check. */
    public boolean listsKinds() {
        return listsKinds;
    }

    public static PathPattern compile(final String glob) {
        final StringBuilder out = new StringBuilder();
        final String g = Text.nfc(glob);
        int i = 0;

        while (i < g.length()) {
            final char c = g.charAt(i);

            if (g.startsWith("**/", i)) {
                out.append("(?:.*/)?");
                i += 3;
            } else if (g.startsWith("**", i)) {
                out.append(".*");
                i += 2;
            } else if (c == '*') {
                out.append("[^/]*");
                i++;
            } else if (g.startsWith("<spex>", i)) {
                out.append("(?<spex>(?:19|20)\\d\\d [^/]+)");
                i += 6;
            } else if (c == '{') {
                final int end = g.indexOf('}', i);
                final String[] inner = g.substring(i + 1, end).split(":", 2);

                out.append("(?<").append(inner[0]).append('>');
                if (inner.length > 1) {
                    final String[] names = inner[1].split("\\|");

                    for (int n = 0; n < names.length; n++) {
                        out.append(n == 0 ? "" : "|").append(Pattern.quote(names[n]));
                    }
                } else {
                    out.append("[^/]+");
                }
                out.append(')');
                i = end + 1;
            } else {
                out.append(Pattern.quote(String.valueOf(c)));
                i++;
            }
        }
        return new PathPattern(glob, Pattern.compile(out.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), g.contains("{kind:"));
    }

    public Optional<Match> match(final String path) {
        final Matcher m = regex.matcher(Text.nfc(path));

        return m.matches() ? Optional.of(new Match(m)) : Optional.empty();
    }

    @Override
    public String toString() {
        return source;
    }
}
