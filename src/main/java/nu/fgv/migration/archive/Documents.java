package nu.fgv.migration.archive;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Reads the archive's spreadsheets as rows of text, and the text of synopses (.txt, .docx, and PDFs that are not scans).
 */
public final class Documents {

    private static final DataFormatter FORMATTER = new DataFormatter(Locale.ROOT);

    private Documents() {
    }

    /** The first sheet's rows, each cell as the text it shows; empty trailing cells left out. */
    public static List<List<String>> rows(final Path xlsx) throws IOException {
        return rows(xlsx, null);
    }

    /** The rows of the sheet of that name (case does not matter), or none when there is no such sheet. */
    public static List<List<String>> rows(final Path xlsx, final @org.jspecify.annotations.Nullable String sheetName) throws IOException {
        final List<List<String>> rows = new ArrayList<>();

        try (InputStream in = Files.newInputStream(xlsx); Workbook workbook = WorkbookFactory.create(in)) {
            Sheet sheet = sheetName == null ? workbook.getSheetAt(0) : null;

            for (int i = 0; sheet == null && i < workbook.getNumberOfSheets(); i++) {
                if (workbook.getSheetName(i).strip().equalsIgnoreCase(sheetName.strip())) {
                    sheet = workbook.getSheetAt(i);
                }
            }
            if (sheet == null) {
                return rows;
            }

            for (final Row row : sheet) {
                final List<String> cells = new ArrayList<>();

                for (int c = 0; c < Math.max(0, row.getLastCellNum()); c++) {
                    final Cell cell = row.getCell(c);

                    cells.add(cell == null ? "" : FORMATTER.formatCellValue(cell).strip());
                }
                while (!cells.isEmpty() && cells.getLast().isEmpty()) {
                    cells.removeLast();
                }
                while (rows.size() < row.getRowNum()) {
                    rows.add(List.of());
                }
                rows.add(cells);
            }
        }
        return rows;
    }

    /** The text of a document, or empty for a scan or a type that is not read. */
    public static Optional<String> text(final Path file) throws IOException {
        final String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        final String text;

        if (name.endsWith(".txt") || name.endsWith(".md")) {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } else if (name.endsWith(".docx")) {
            try (InputStream in = Files.newInputStream(file); XWPFDocument doc = new XWPFDocument(in);
                 XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
                text = extractor.getText();
            }
        } else if (name.endsWith(".pdf")) {
            try (PDDocument doc = Loader.loadPDF(file.toFile())) {
                text = new PDFTextStripper().getText(doc);
            }
        } else {
            return Optional.empty();
        }

        final String clean = text.replace("\r", "").replaceAll("[ \t]+\n", "\n").replaceAll("\n{3,}", "\n\n").strip();

        // A scanned PDF has no text, or only a few stray characters
        return clean.length() < 40 ? Optional.empty() : Optional.of(clean);
    }
}
