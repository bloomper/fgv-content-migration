package nu.fgv.migration.archive;

import nu.fgv.migration.Rules;
import nu.fgv.migration.Text;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The spreadsheets of a spex folder (content-import.md, 2.1), read by their header names, so the columns may be in any
 * order and an unknown column is reported rather than lost.
 */
public final class SpexSheets {

    /** A row of the music spreadsheet; {@code row} (1-based) gives its source key. */
    public record NumberRow(int row, Integer position, String title, Map<String, String> fields,
                            Map<String, List<String>> credits) {
    }

    public record CharacterRow(int row, String name, String description) {
    }

    public record SceneRow(int row, int act, int position, String title, String place, boolean intervalAfter) {
    }

    private static final Pattern ACT = Pattern.compile("(?i)akt\\s+([IVX]+|\\d+)\\b.*");
    private static final Pattern INTERVAL = Pattern.compile("(?i)paus|mellanakt|intermission");
    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\s*(\\d+)(?:[.,]0+)?\\s*$");
    private static final Pattern NAME_SEPARATORS = Pattern.compile("\\s*(?:,|/|&|\\+|;|\\boch\\b|\\bsamt\\b)\\s*");

    private SpexSheets() {
    }

    /** Field to value, for the fields that have a value. */
    public static Map<String, String> information(final Path xlsx) throws IOException {
        final Map<String, String> fields = new LinkedHashMap<>();
        final List<List<String>> rows = Documents.rows(xlsx);

        for (final List<String> row : rows.subList(Math.min(1, rows.size()), rows.size())) {
            if (row.size() > 1 && !row.get(0).isBlank() && !row.get(1).isBlank()) {
                fields.put(row.get(0).strip(), row.get(1).strip());
            }
        }
        return fields;
    }

    public static List<CharacterRow> characters(final Path xlsx) throws IOException {
        final List<CharacterRow> characters = new ArrayList<>();
        final Table table = Table.of(Documents.rows(xlsx));

        for (int r = 0; r < table.rows().size(); r++) {
            final String name = table.get(r, "Roll");

            if (!name.isBlank()) {
                characters.add(new CharacterRow(r + 1, name, Text.blankToNull(table.get(r, "Beskrivning"))));
            }
        }
        return characters;
    }

    /** Scenes by act: a row {@code AKT II} starts an act, a row {@code Paus} marks an interval after the scene before. */
    public static List<SceneRow> scenes(final Path xlsx) throws IOException {
        final List<SceneRow> scenes = new ArrayList<>();
        final Table table = Table.of(Documents.rows(xlsx));
        int act = 1;
        int position = 0;

        for (int r = 0; r < table.rows().size(); r++) {
            final String title = table.get(r, "Scen");
            final String place = table.get(r, "Plats");
            final Matcher actRow = ACT.matcher(title);

            if (actRow.matches()) {
                act = number(actRow.group(1));
                position = 0;
                if (place.isBlank()) {
                    continue;
                }
            }
            if (INTERVAL.matcher(title).lookingAt() && place.isBlank()) {
                if (!scenes.isEmpty()) {
                    final SceneRow last = scenes.removeLast();

                    scenes.add(new SceneRow(last.row(), last.act(), last.position(), last.title(), last.place(), true));
                }
                continue;
            }
            if (title.isBlank() && place.isBlank()) {
                continue;
            }
            position++;
            scenes.add(new SceneRow(r + 1, act, position, title.isBlank() ? "Scen " + position : title, Text.blankToNull(place), false));
        }
        return scenes;
    }

    /**
     * The numbers: what each column becomes is in {@code number-columns.tsv}; credit columns are split into names.
     * Rows with neither title nor original song are left out.
     */
    public static List<NumberRow> numbers(final Path xlsx, final Rules rules, final List<String> unknownColumns) throws IOException {
        final List<NumberRow> numbers = new ArrayList<>();
        final Table table = Table.of(Documents.rows(xlsx));

        for (final String column : table.header()) {
            if (!column.isBlank() && rules.numberColumn(column).isEmpty() && !unknownColumns.contains(column)) {
                unknownColumns.add(column);
            }
        }
        for (int r = 0; r < table.rows().size(); r++) {
            final Map<String, String> fields = new LinkedHashMap<>();
            final Map<String, List<String>> credits = new LinkedHashMap<>();
            Integer position = null;
            String title = "";

            for (final String column : table.header()) {
                final String value = table.get(r, column);
                final String target = rules.numberColumn(column).orElse("ignore");

                if (value.isBlank() || "ignore".equals(target)) {
                    continue;
                }
                if (!"position".equals(target) && Text.placeholder(value)) {
                    continue;
                }
                if ("position".equals(target)) {
                    final Matcher m = LEADING_NUMBER.matcher(value);

                    position = m.matches() ? Integer.valueOf(m.group(1)) : null;
                } else if ("title".equals(target)) {
                    title = value;
                } else if (target.startsWith("credit:")) {
                    credits.put(target.substring(7), names(value));
                } else {
                    fields.put(target, value);
                }
            }
            if (!title.isBlank() || fields.containsKey("originalTitle")) {
                numbers.add(new NumberRow(r + 1, position, title, fields, credits));
            }
        }
        return numbers;
    }

    /** Names in a credit cell: {@code "Pelle, Kalle och Lisa"} is three; question marks and "okänd" are none. */
    public static List<String> names(final String cell) {
        final List<String> names = new ArrayList<>();

        for (final String name : NAME_SEPARATORS.split(cell)) {
            final String clean = name.strip().replaceAll("\\s+", " ");

            if (!clean.isEmpty() && !clean.matches("\\?+|(?i)okänd|(?i)vet ej|-+")) {
                names.add(clean);
            }
        }
        return names;
    }

    static int number(final String roman) {
        if (roman.matches("\\d+")) {
            return Integer.parseInt(roman);
        }

        int total = 0;
        int previous = 0;

        for (int i = roman.length() - 1; i >= 0; i--) {
            final int value = switch (Character.toUpperCase(roman.charAt(i))) {
                case 'I' -> 1;
                case 'V' -> 5;
                case 'X' -> 10;
                default -> 0;
            };

            total += value < previous ? -value : value;
            previous = Math.max(previous, value);
        }
        return Math.max(1, total);
    }

    /** A sheet with a header row; cells by header name, compared without case. */
    record Table(List<String> header, List<List<String>> rows) {

        static Table of(final List<List<String>> all) {
            if (all.isEmpty()) {
                return new Table(List.of(), List.of());
            }
            return new Table(all.getFirst(), all.subList(1, all.size()));
        }

        String get(final int row, final String column) {
            for (int c = 0; c < header.size(); c++) {
                if (header.get(c).strip().toLowerCase(Locale.ROOT).equals(column.toLowerCase(Locale.ROOT))) {
                    final List<String> cells = rows.get(row);

                    return c < cells.size() ? cells.get(c) : "";
                }
            }
            return "";
        }
    }
}
