package nu.fgv.migration;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Text helpers: Unicode normalisation, keys for comparing titles, and similarity.
 */
public final class Text {

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern ROMAN = Pattern.compile("(?=[ivxlc]{2,}$)c{0,3}(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})");

    private Text() {
    }

    public static String nfc(final String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC);
    }

    /**
     * A key for comparing names: lower case, without accents except å, ä and ö, æ as ae, Roman numerals as numbers,
     * punctuation as single spaces: {@code "Cæsarion"} and {@code "caesarion"}, {@code "Erik XIV"} and {@code "Erik 14"}.
     */
    public static String key(final String text) {
        final String lower = nfc(text).toLowerCase(Locale.ROOT)
                .replace("å", "\u0001").replace("ä", "\u0002").replace("ö", "\u0003");
        final String plain = MARKS.matcher(Normalizer.normalize(lower, Normalizer.Form.NFD)).replaceAll("")
                .replace("\u0001", "å").replace("\u0002", "ä").replace("\u0003", "ö");

        final StringBuilder out = new StringBuilder();

        for (final String word : NOT_WORD.matcher(plain.replace("æ", "ae").replace("ø", "ö")).replaceAll(" ").strip().split(" ")) {
            out.append(out.isEmpty() ? "" : " ").append(ROMAN.matcher(word).matches() ? String.valueOf(roman(word)) : word);
        }
        return out.toString();
    }

    /** XIV as 14, so "Erik XIV" and "Erik 14" are one title; single letters stay ("i" is a word). */
    private static int roman(final String numeral) {
        int total = 0;
        int previous = 0;

        for (int i = numeral.length() - 1; i >= 0; i--) {
            final int value = switch (numeral.charAt(i)) {
                case 'i' -> 1;
                case 'v' -> 5;
                case 'x' -> 10;
                case 'l' -> 50;
                default -> 100;
            };

            total += value < previous ? -value : value;
            previous = Math.max(previous, value);
        }
        return total;
    }

    /** 1 for equal keys, falling towards 0 with the edit distance between them. */
    public static double similarity(final String a, final String b) {
        final String x = key(a);
        final String y = key(b);

        if (x.equals(y)) {
            return 1;
        }
        if (x.isEmpty() || y.isEmpty()) {
            return 0;
        }

        final int[] previous = new int[y.length() + 1];
        final int[] current = new int[y.length() + 1];

        for (int j = 0; j <= y.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= x.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= y.length(); j++) {
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + (x.charAt(i - 1) == y.charAt(j - 1) ? 0 : 1));
            }
            System.arraycopy(current, 0, previous, 0, current.length);
        }
        return 1 - (double) previous[y.length()] / Math.max(x.length(), y.length());
    }

    private static final Pattern DASHES = Pattern.compile("[\\s\\-\u2013\\u2014.?]*");

    /**
     * Whether a spreadsheet cell only says that there is nothing: empty, dashes, dots or question marks, "okänd",
     * "n/a", or a dropdown's default ("ospecificerad"). Such cells are left out rather than shown as text.
     */
    public static boolean placeholder(final String text) {
        if (text == null || DASHES.matcher(text).matches()) {
            return true;
        }
        return switch (text.strip().toLowerCase(Locale.ROOT)) {
            case "n/a", "na", "okänd", "okänt", "saknas", "ospecificerad", "ej angiven", "inget" -> true;
            default -> false;
        };
    }

    /** Null for blank text, else the text without surrounding space. */
    public static String blankToNull(final String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }
}
