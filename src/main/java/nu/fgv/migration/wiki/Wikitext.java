package nu.fgv.migration.wiki;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The old wiki's text: templates (the infoboxes) as fields, and the rest as Spexipedia's Markdown, with
 * {@code [[Title|label]]} links kept as they are, images as {@code ![caption](import:<key>)}, and tables as Markdown
 * tables.
 */
public final class Wikitext {

    /** A template: its name and its named fields, values as wikitext. */
    public record Template(String name, Map<String, String> fields) {
    }

    private static final Pattern REDIRECT = Pattern.compile("(?is)^\\s*#(?:redirect|omdirigering)\\s*\\[\\[([^\\]|#]+)");
    private static final Pattern CATEGORY = Pattern.compile("(?i)\\[\\[\\s*(?:kategori|category)\\s*:[^\\]]*]]");
    private static final Pattern FILE = Pattern.compile("(?i)\\[\\[\\s*(?:fil|bild|file|image)\\s*:([^|\\]]+)((?:\\|[^\\[\\]]*(?:\\[\\[[^\\]]*]][^\\[\\]]*)*)*)]]");
    private static final Pattern HEADING = Pattern.compile("(?m)^(={1,6})\\s*(.+?)\\s*\\1\\s*$");
    private static final Pattern EXTERNAL = Pattern.compile("(?<!\\[)\\[(https?://[^\\s\\]]+)(?:\\s+([^\\]]+))?]");
    private static final Pattern NAMESPACED_LINK = Pattern.compile("\\[\\[:?(?i:kategori|category|spexipedia|användare|mall):([^\\]|]+)(?:\\|([^\\]]+))?]]");
    private static final Pattern TAG = Pattern.compile("(?i)</?(?:span|div|center|small|big|font|u|s|sup|sub|p|tt|nowiki|blockquote)\\b[^>]*>");
    private static final Pattern REF = Pattern.compile("(?is)<ref[^>/]*>(.*?)</ref>|<ref[^>]*/>");
    private static final Pattern BR = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern MAGIC = Pattern.compile("__[A-ZÅÄÖ]+__");
    private static final Pattern COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern LINK_IN_CELL = Pattern.compile("\\[\\[([^\\]|]+)\\|([^\\]]+)]]");

    private Wikitext() {
    }

    public static Optional<String> redirect(final String text) {
        final Matcher m = REDIRECT.matcher(text);

        return m.find() ? Optional.of(m.group(1).strip()) : Optional.empty();
    }

    /** The templates at the top level of the text, in order. */
    public static List<Template> templates(final String text) {
        final List<Template> templates = new ArrayList<>();
        int i = text.indexOf("{{");

        while (i >= 0) {
            final int end = closing(text, i);

            if (end < 0) {
                break;
            }
            templates.add(template(text.substring(i + 2, end - 2)));
            i = text.indexOf("{{", end);
        }
        return templates;
    }

    /** The text without templates. */
    public static String withoutTemplates(final String text) {
        final StringBuilder out = new StringBuilder();
        int from = 0;
        int i = text.indexOf("{{");

        while (i >= 0) {
            final int end = closing(text, i);

            if (end < 0) {
                break;
            }
            out.append(text, from, i);
            from = end;
            i = text.indexOf("{{", end);
        }
        return out.append(text.substring(from)).toString();
    }

    /**
     * Spexipedia's Markdown for wikitext without its templates. {@code images} gives the import key for a file name,
     * or empty to leave the image out.
     */
    public static String toMarkdown(final String wikitext, final Function<String, Optional<String>> images) {
        String text = COMMENT.matcher(withoutTemplates(wikitext)).replaceAll("");

        text = CATEGORY.matcher(text).replaceAll("");
        text = MAGIC.matcher(text).replaceAll("");
        text = replace(FILE, text, m -> {
            final String[] options = m.group(2).isEmpty() ? new String[0] : m.group(2).substring(1).split("\\|");
            String caption = "";

            for (final String option : options) {
                final String o = option.strip();

                if (!o.matches("(?i)thumb|miniatyr|mini|left|right|center|vänster|höger|none|frame|frameless|ram|\\d+(x\\d+)?px|upright.*|border|alt=.*|link=.*")) {
                    caption = o;
                }
            }

            final String alt = caption.replaceAll("\\[\\[(?:[^\\]|]*\\|)?([^\\]]*)]]", "$1").replace("]", "");

            return images.apply(m.group(1).strip()).map(key -> "\n\n![" + alt + "](import:" + key + ")\n\n").orElse("");
        });
        text = REF.matcher(text).replaceAll(m -> m.group(1) == null ? "" : Matcher.quoteReplacement(" (" + m.group(1).strip() + ")"));
        text = tables(text);
        text = lineBreaks(text);
        text = TAG.matcher(text).replaceAll("");
        // Lists before headings and bold, whose Markdown starts lines with # and *
        text = lists(text);
        text = HEADING.matcher(text).replaceAll(m -> "#".repeat(Math.max(2, m.group(1).length())) + " " + Matcher.quoteReplacement(m.group(2)));
        text = text.replaceAll("'''''(.+?)'''''", "***$1***").replaceAll("'''(.+?)'''", "**$1**").replaceAll("''(.+?)''", "*$1*");
        text = replace(EXTERNAL, text, m -> m.group(2) == null ? "<" + m.group(1) + ">" : "[" + m.group(2).strip() + "](" + m.group(1) + ")");
        text = NAMESPACED_LINK.matcher(text).replaceAll(m -> Matcher.quoteReplacement(m.group(2) != null ? m.group(2) : m.group(1)));
        return text.replaceAll("[ \t]+\n", "\n").replaceAll("\n{3,}", "\n\n").strip();
    }

    private static String lists(final String text) {
        final StringBuilder out = new StringBuilder();

        for (final String line : text.split("\n", -1)) {
            final Matcher m = Pattern.compile("^([*#:;]+)\\s*(.*)$").matcher(line);

            if (!m.matches()) {
                out.append(line).append('\n');
                continue;
            }

            final String marks = m.group(1);
            final String indent = "  ".repeat(marks.length() - 1);
            final char last = marks.charAt(marks.length() - 1);

            out.append(switch (last) {
                case '*' -> indent + "- " + m.group(2);
                case '#' -> indent + "1. " + m.group(2);
                case ';' -> "**" + m.group(2).replaceFirst("\\s*:\\s*", "**: ").replaceFirst("^(?!.*\\*\\*: )(.*)$", "$1**");
                default -> indent + m.group(2);
            }).append('\n');
        }
        return out.toString();
    }

    /** Tables {@code {| … |}} as Markdown tables; the first row is the header. */
    static String tables(final String text) {
        final StringBuilder out = new StringBuilder();
        int from = 0;
        int i = text.indexOf("{|");

        while (i >= 0) {
            final int end = text.indexOf("\n|}", i);

            if (end < 0) {
                break;
            }
            out.append(text, from, i).append("\n\n").append(table(text.substring(i, end))).append("\n\n");
            from = end + 3;
            i = text.indexOf("{|", from);
        }
        return out.append(text.substring(from)).toString();
    }

    /** The rows of a table, each a list of cells as wikitext. */
    public static List<List<String>> rows(final String table) {
        final List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();

        for (final String raw : table.split("\n")) {
            final String line = raw.strip();

            if (line.startsWith("{|") || line.startsWith("|+")) {
                continue;
            }
            if (line.startsWith("|-") || line.startsWith("|}")) {
                if (!row.isEmpty()) {
                    rows.add(row);
                }
                row = new ArrayList<>();
                continue;
            }
            if (line.startsWith("!") || line.startsWith("|")) {
                final String protectedLine = protectLinks(line.substring(1));

                for (final String cell : protectedLine.split(line.startsWith("!") ? "!!|\\|\\|" : "\\|\\|")) {
                    row.add(unprotect(content(cell)).strip());
                }
            } else if (!row.isEmpty()) {
                row.set(row.size() - 1, row.getLast() + " " + line);
            }
        }
        if (!row.isEmpty()) {
            rows.add(row);
        }
        return rows;
    }

    /** A break at the end of a block, or in a table cell, where Markdown shows a backslash for it, is none. */
    private static final Pattern BREAK_AT_END = Pattern.compile("(?:\\s*<br\\s*/?>)+[ \t]*(?=\n[ \t]*(?:\n|[#*>|:;-]|\\d+\\.)|\\n?\\z)", Pattern.CASE_INSENSITIVE);

    /**
     * {@code <br>} as a Markdown hard break (a backslash at the end of the line) inside text, nothing at the end of a
     * paragraph (a backslash there shows as one), and a space in a table row, which has no room for a break.
     */
    private static final Pattern BR_AT_LINE_END = Pattern.compile("(?i)<br\\s*/?>[ \t]*$");

    static String lineBreaks(final String text) {
        final String[] lines = BREAK_AT_END.matcher(text).replaceAll("").split("\n", -1);

        for (int i = 0; i < lines.length; i++) {
            lines[i] = lines[i].startsWith("|") ? BR.matcher(lines[i]).replaceAll(" ")
                    : BR.matcher(BR_AT_LINE_END.matcher(lines[i]).replaceAll("\\\\")).replaceAll("\\\\\n");
        }
        return String.join("\n", lines);
    }

    private static String table(final String table) {
        final List<List<String>> rows = rows(table);

        if (rows.isEmpty()) {
            return "";
        }

        final int columns = rows.stream().mapToInt(List::size).max().orElse(1);
        final StringBuilder out = new StringBuilder();

        for (int r = 0; r < rows.size(); r++) {
            final List<String> cells = new ArrayList<>(rows.get(r));

            while (cells.size() < columns) {
                cells.add("");
            }
            out.append("| ").append(String.join(" | ", cells.stream().map(Wikitext::cell).toList())).append(" |\n");
            if (r == 0) {
                out.append("|").append(" --- |".repeat(columns)).append('\n');
            }
        }
        return out.toString().strip();
    }

    /** A cell for a Markdown table: one line, no pipes but those of links' labels, which lose their label. */
    private static String cell(final String wikitext) {
        return LINK_IN_CELL.matcher(wikitext).replaceAll("[[$1]]").replace("\n", " ").replace("|", "/");
    }

    /** A cell's content, without attributes such as {@code style="…" |}. */
    private static String content(final String cell) {
        final int bar = cell.indexOf('|');

        return bar >= 0 && cell.substring(0, bar).contains("=") ? cell.substring(bar + 1) : cell;
    }

    private static String protectLinks(final String text) {
        final StringBuilder out = new StringBuilder();
        int depth = 0;

        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);

            if (text.startsWith("[[", i) || text.startsWith("{{", i)) {
                depth++;
            } else if ((text.startsWith("]]", i) || text.startsWith("}}", i)) && depth > 0) {
                depth--;
            }
            out.append(c == '|' && depth > 0 ? '\u0000' : c);
        }
        return out.toString();
    }

    private static String unprotect(final String text) {
        return text.replace('\u0000', '|');
    }

    private static Template template(final String inner) {
        final String[] parts = protectLinks(inner).split("\\|");
        final Map<String, String> fields = new LinkedHashMap<>();

        for (int p = 1; p < parts.length; p++) {
            final String part = unprotect(parts[p]);
            final int eq = part.indexOf('=');

            if (eq > 0) {
                fields.put(part.substring(0, eq).strip().toLowerCase(Locale.ROOT), part.substring(eq + 1).strip());
            } else {
                fields.put(String.valueOf(p), part.strip());
            }
        }
        return new Template(unprotect(parts[0]).strip(), fields);
    }

    /** The index just after the {@code }}} closing the template at {@code start}, or -1. */
    private static int closing(final String text, final int start) {
        int depth = 0;

        for (int i = start; i < text.length() - 1; i++) {
            if (text.startsWith("{{", i)) {
                depth++;
                i++;
            } else if (text.startsWith("}}", i)) {
                depth--;
                i++;
                if (depth == 0) {
                    return i + 1;
                }
            }
        }
        return -1;
    }

    private static String replace(final Pattern pattern, final String text, final Function<Matcher, String> replacement) {
        final Matcher m = pattern.matcher(text);
        final StringBuilder out = new StringBuilder();

        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(replacement.apply(m)));
        }
        return m.appendTail(out).toString();
    }
}
