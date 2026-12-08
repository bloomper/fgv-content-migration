package nu.fgv.migration.propose;

import nu.fgv.migration.Text;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Titles and labels made from file names, which people read in the applications: {@code 2013_Bellman_akt1} is
 * "Akt 1" once the year and the spex are taken off, and {@code IMG_0429} says nothing at all.
 */
final class FileTitles {

    /** What a camera or a phone names a file: nothing that says what it shows. */
    private static final Pattern CAMERA = Pattern.compile(
            "^(?:(?:IMG|MVI|DSC|DSCN|DSCF|PXL|VID|MOV|GOPR|GP|P|MG|CIMG|SAM|MAH)[ _-]?\\d{3,}"
                    + "|[0-9A-Z]{4}\\d{4}"
                    + "|\\d{8}[ _-]\\d{4,6}"
                    + "|(?:Film|Video|Movie|Screen Recording)[ _-]\\d{4}-\\d{2}-\\d{2}.*"
                    + "|\\d{4}-\\d{2}-\\d{2}[ _-].*"
                    + "|\\d+)(?:[ _(-]\\d+\\)?)*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR_FIRST = Pattern.compile("^(?:19|20)\\d{2}\\b[ \\-–:]*");
    private static final Pattern REVIVAL = Pattern.compile("(?i)\\(?\\bnyupp(?:s[aä]ttning)?\\s*(?:19|20)?\\d{0,4}\\)?");
    private static final Pattern ACT = Pattern.compile("(?i)\\bakt\\s*(\\d+)(?:\\s*-\\s*(\\d+))?");
    private static final Pattern LEADING_PUNCTUATION = Pattern.compile("^[\\s\\-–:.,]+|[\\s\\-–:.,]+$");

    private FileTitles() {
    }

    /** A file name read as words: underscores are spaces, and spaces are single. */
    static String humanize(final String name) {
        return name.replace('_', ' ').replaceAll("\\s+", " ").strip();
    }

    /** Whether the name is what a camera gave the file, which says nothing about what it shows. */
    static boolean cameraName(final String name) {
        return CAMERA.matcher(humanize(name).replace(".", " ").replaceAll("\\s+", " ").strip()).matches()
                || CAMERA.matcher(name.strip()).matches();
    }

    /**
     * What a file name says beyond the year and the spex it starts with, as a label: {@code 2013_Bellman_akt1} of
     * Bellman is "Akt 1", {@code 1950_Caesarion_nyuppsattning_2008_bonus} of Cæsarion is "Bonus". Null when nothing
     * is left or what is left is a camera name.
     *
     * @param spexTitles the titles the spex goes by, e.g. its own and its original's
     */
    static @Nullable String label(final String baseName, final List<String> spexTitles) {
        if (cameraName(baseName)) {
            return null;
        }

        String text = humanize(baseName);

        text = YEAR_FIRST.matcher(text).replaceFirst("");
        for (final String title : spexTitles) {
            text = withoutLeading(text, title);
        }
        text = REVIVAL.matcher(text).replaceAll(" ");
        text = YEAR_FIRST.matcher(LEADING_PUNCTUATION.matcher(text).replaceAll("")).replaceFirst("");
        text = ACT.matcher(text).replaceAll(match -> "Akt " + match.group(1) + (match.group(2) == null ? "" : "–" + match.group(2)));
        text = LEADING_PUNCTUATION.matcher(text.replaceAll("\\s+", " ")).replaceAll("");
        if (text.isBlank() || cameraName(text)) {
            return null;
        }
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** The text without the words of the title at its start, however the title was spaced; as it was when it does not start with it. */
    static String withoutLeading(final String text, final String title) {
        final String wanted = Text.key(title).replace(" ", "");

        if (wanted.isEmpty()) {
            return text;
        }

        final String[] words = text.split(" ");
        final StringBuilder seen = new StringBuilder();

        for (int i = 0; i < words.length; i++) {
            seen.append(Text.key(words[i]).replace(" ", ""));
            if (seen.toString().equals(wanted)) {
                return String.join(" ", java.util.Arrays.copyOfRange(words, i + 1, words.length));
            }
            if (!wanted.startsWith(seen.toString())) {
                return text;
            }
        }
        return text;
    }

}
