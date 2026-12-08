package nu.fgv.migration.propose;

import nu.fgv.migration.Text;
import nu.fgv.migration.archive.SpexSheets.NumberRow;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Matches a file to a number of its spex's music spreadsheet (content-import.md, 6.2, steps 4–5): by the leading
 * number of its name (or its folder's) and its title. Both agreeing is exact; the title alone is fuzzy with its score;
 * the number alone counts only when the name has no other words.
 */
public final class NumberMatcher {

    public record NumberMatch(NumberRow number, String how, double score, String why) {

        public Map<String, Object> note() {
            return Records.match(how, score, why);
        }
    }

    private static final Pattern LEADING = Pattern.compile("^\\s*(?:(?:nr|nummer|låt|track|spår)\\s*)?(\\d{1,3})\\b[\\s.\\-_)]*(.*)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final List<NumberRow> numbers;
    private final double threshold;

    public NumberMatcher(final List<NumberRow> numbers, final double threshold) {
        this.numbers = numbers;
        this.threshold = threshold;
    }

    /**
     * A file name without the spex it starts with: {@code "1995 Snorre - 10 Blåsblues"} in the folder {@code "1995 Snorre"}
     * is {@code "10 Blåsblues"}, so that the year is not taken for a number. Other names are left as they are.
     */
    public static String withoutSpex(final String name, final String spexFolder) {
        if (spexFolder == null || spexFolder.isBlank() || !name.regionMatches(true, 0, spexFolder, 0, spexFolder.length())) {
            return name;
        }

        final String after = name.substring(spexFolder.length());

        if (!after.isEmpty() && !Character.isWhitespace(after.charAt(0)) && "-\u2013\u2014:_.".indexOf(after.charAt(0)) < 0) {
            return name;
        }

        final String rest = after.replaceFirst("^\\s*[-\u2013\u2014:_.]?\\s*", "").strip();

        return rest.isEmpty() ? name : rest;
    }

    /** The leading number of a name, and the rest. */
    public static Map.Entry<Integer, String> split(final String name) {
        final Matcher m = LEADING.matcher(name);

        return m.matches() ? Map.entry(Integer.parseInt(m.group(1)), m.group(2).strip()) : Map.entry(-1, name.strip());
    }

    /**
     * The file's own name and its nearest folder first; failing that, a numbered folder above it that names a number by
     * position <em>and</em> by title ({@code 8. MockasInsikt Del 1/Bass Guitar.pdf}): the files of an arrangement are
     * often named after the instrument only. A folder whose number agrees but whose title does not is left to a person.
     *
     * @param folders the folders above the file, nearest first
     */
    public Optional<NumberMatch> match(final String baseName, final List<String> folders) {
        final Optional<NumberMatch> direct = match(baseName, folders.isEmpty() ? "" : folders.getFirst());

        if (direct.isPresent()) {
            return direct;
        }
        for (final String folder : folders) {
            final Map.Entry<Integer, String> split = split(folder);

            if (split.getKey() < 0 || split.getValue().isBlank()) {
                continue;
            }
            for (final NumberRow number : numbers) {
                if (number.position() != null && number.position() == split.getKey().intValue() && !number.title().isBlank()) {
                    final double score = score(number.title(), split.getValue());

                    if (score >= 0.5) {
                        return Optional.of(new NumberMatch(number, "fuzzy", score,
                                "number " + split.getKey() + " and title, by the folder " + folder));
                    }
                }
            }
        }
        return Optional.empty();
    }

    public Optional<NumberMatch> match(final String baseName, final String folderName) {
        final Map.Entry<Integer, String> own = split(baseName);
        final Map.Entry<Integer, String> folder = split(folderName);
        // A folder such as "05. Låt 3 - Störst" names the number when the file itself does not
        final boolean byFolder = own.getKey() < 0 && own.getValue().isBlank() || own.getKey() < 0 && folder.getKey() >= 0 && score(folder.getValue(), own.getValue()) < 0.5;
        final int position = byFolder ? folder.getKey() : own.getKey();
        final String title = byFolder ? folder.getValue() : own.getValue();
        NumberRow byPosition = null;
        NumberRow byTitle = null;
        double best = 0;

        for (final NumberRow number : numbers) {
            if (number.position() != null && number.position() == position) {
                byPosition = number;
            }

            final double score = title.isBlank() || number.title().isBlank() ? 0 : score(number.title(), title);

            if (score > best) {
                best = score;
                byTitle = number;
            }
        }
        if (byPosition != null && byPosition == byTitle && best >= 0.5) {
            return Optional.of(new NumberMatch(byPosition, "exact", 1, "number " + position + " and title"));
        }
        if (byTitle != null && best >= threshold) {
            return Optional.of(new NumberMatch(byTitle, "fuzzy", best, "title like " + byTitle.title()));
        }
        if (byPosition != null && Text.key(title).replaceAll("\\d", "").isBlank()) {
            return Optional.of(new NumberMatch(byPosition, "fuzzy", 0.7, "number " + position + " only"));
        }
        return Optional.empty();
    }

    /** Similarity, or 0.9 when one title holds the other as words (file names often add the spex or a part). */
    private static double score(final String numberTitle, final String text) {
        final String a = " " + Text.key(numberTitle) + " ";
        final String b = " " + Text.key(text) + " ";

        if (a.length() > 5 && b.contains(a) || b.length() > 5 && a.contains(b)) {
            return Math.max(0.9, Text.similarity(numberTitle, text));
        }
        return Text.similarity(numberTitle, text);
    }
}
