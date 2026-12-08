package nu.fgv.migration.propose;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Rules;
import nu.fgv.migration.Text;
import nu.fgv.migration.archive.Documents;
import nu.fgv.migration.archive.SpexSheets;
import nu.fgv.migration.archive.SpexSheets.CharacterRow;
import nu.fgv.migration.archive.SpexSheets.NumberRow;
import nu.fgv.migration.archive.SpexSheets.SceneRow;
import nu.fgv.migration.propose.ArchivePlacer.Placed;
import nu.fgv.migration.propose.Proposal.Group;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static nu.fgv.migration.propose.Records.of;
import static nu.fgv.migration.propose.Records.put;

/**
 * Spexipedia from the archive (content-import.md, 6.2, step 2): per spex folder a page (texts from the Information
 * spreadsheet, the synopsis, poster, rebus, vest and scenography), characters with their sketches, scenes and numbers
 * with credits. Spex are not created: each folder is matched to a spex Spexipedia has from Spexregister.
 */
@Component
public class SpexipediaProposer {

    /** Spexipedia's default image sections and the vest, by name. */
    static final String SCENOGRAPHY = "Scenografi";
    static final String OTHER_IMAGES = "Övriga bilder";
    static final String VEST = "Spexvästen";

    static final Set<String> TARGETS = Set.of("spexipedia.information", "spexipedia.characters", "spexipedia.scenes",
            "spexipedia.numbers", "spexipedia.poster", "spexipedia.rebus", "spexipedia.rebusSolution", "spexipedia.vest",
            "spexipedia.scenography", "spexipedia.pageImage", "spexipedia.characterImage", "spexipedia.synopsis");

    private final ArchivePlacer placer;
    private final SpexData spexData;
    private final Rules rules;
    private final MigrationProperties properties;

    public SpexipediaProposer(final ArchivePlacer placer, final SpexData spexData, final Rules rules,
                              final MigrationProperties properties) {
        this.placer = placer;
        this.spexData = spexData;
        this.rules = rules;
        this.properties = properties;
    }

    public Proposal propose() throws IOException {
        final Proposal.Builder proposal = Proposal.builder("spexipedia", "spexipedia", "pages", "characters", "scenes", "numbers");
        final Map<String, List<Placed>> byGroup = new LinkedHashMap<>();

        for (final Placed placed : placer.place("spexipedia", TARGETS)) {
            byGroup.computeIfAbsent(placed.groupKey(), k -> new ArrayList<>()).add(placed);
        }
        for (final List<Placed> files : byGroup.values()) {
            folder(proposal, files);
        }
        spexData.unknownColumns().forEach(column -> proposal.unplaced("(column) " + column, "a music spreadsheet column number-columns.tsv does not name"));
        return proposal.build();
    }

    private void folder(final Proposal.Builder proposal, final List<Placed> files) throws IOException {
        final Placed first = files.getFirst();
        final String folder = first.spexKey();
        final String spexId = first.spexId().map(Object::toString).orElse(null);
        final Group group = proposal.group(first.groupKey(), first.matchNote());
        final Map<String, Object> page = of("sourceKey", "archive:" + first.groupKey());

        // Kept when null, so a person sees where to put the spex of a folder nobody matched
        page.put("spexId", spexId);
        final List<Map<String, Object>> images = new ArrayList<>();
        final List<Map<String, Object>> facts = new ArrayList<>();
        final List<CharacterRow> characters = new ArrayList<>();
        final Map<Integer, List<Map<String, Object>>> characterImages = new LinkedHashMap<>();
        final List<Placed> sketches = new ArrayList<>();

        for (final Placed placed : files) {
            final String path = placed.file().path();
            final Path file = properties.archiveFile(path);
            final String type = rules.mediaType(path);

            if (placed.placement().is("spexipedia.information")) {
                for (final Map.Entry<String, String> field : SpexSheets.information(file).entrySet()) {
                    final Optional<String> target = rules.informationField(field.getKey());

                    if (target.isEmpty()) {
                        proposal.unplaced(path + " → " + field.getKey(), "a field information.tsv does not name");
                    } else if (target.get().startsWith("fact:")) {
                        facts.add(of("kind", target.get().substring(5), "value", field.getValue()));
                    } else if (!"ignore".equals(target.get())) {
                        put(page, target.get(), field.getValue());
                    }
                }
            } else if (placed.placement().is("spexipedia.characters")) {
                characters.addAll(SpexSheets.characters(file));
            } else if (placed.placement().is("spexipedia.scenes")) {
                for (final SceneRow scene : SpexSheets.scenes(file)) {
                    proposal.add(group, "scenes", of("sourceKey", "archive:" + folder + "/Scener/" + scene.row(), "spexId", spexId,
                            "act", scene.act(), "position", scene.position(), "title", scene.title(), "place", scene.place(),
                            "intervalAfter", scene.intervalAfter() ? Boolean.TRUE : null));
                }
            } else if (placed.placement().is("spexipedia.numbers")) {
                numbers(proposal, group, folder, spexId);
            } else if (placed.placement().is("spexipedia.synopsis")) {
                if (!page.containsKey("synopsis")) {
                    final Optional<String> text = Documents.text(file);

                    if (text.isPresent()) {
                        page.put("synopsis", text.get());
                        page.put("_synopsisFrom", path);
                    }
                }
            } else if (!"image".equals(type)) {
                proposal.unplaced(path, "not an image Spexipedia shows (" + (type.isEmpty() ? "unknown type" : type) + ")");
            } else if (placed.placement().is("spexipedia.characterImage")) {
                sketches.add(placed);
            } else {
                final String key = placed.placement().is("spexipedia.poster") ? "poster"
                        : placed.placement().is("spexipedia.rebusSolution") ? "rebusSolution"
                        : placed.placement().is("spexipedia.rebus") ? "rebus" : null;
                final Map<String, Object> ref = proposal.file(placed.file().sha256(), path, placed.file().name());

                if (key != null && !page.containsKey(key)) {
                    page.put(key, ref);
                } else if (key != null) {
                    proposal.unplaced(path, "a second " + key + "; the page has one");
                } else {
                    // Sections are data in Spexipedia (its spec, 4.2): the image sections and the vest by the names of its
                    // default section kinds, which their aliases also match
                    final boolean vest = placed.placement().is("spexipedia.vest");
                    final String section = vest ? VEST : placed.placement().is("spexipedia.scenography") ? SCENOGRAPHY : OTHER_IMAGES;

                    images.add(of("section", section, "kind", vest ? null : placed.kind(), "file", ref));
                }
            }
        }

        // Sketches go to the character their file names; the longest name wins, so "Kung Erik" beats "Erik"
        final List<CharacterRow> byLength = characters.stream().sorted(Comparator.comparingInt((CharacterRow c) -> -Text.key(c.name()).length())).toList();

        for (final Placed sketch : sketches) {
            final String name = " " + Text.key(sketch.file().baseName()) + " ";
            final Optional<CharacterRow> character = byLength.stream()
                    .filter(c -> Text.key(c.name()).length() >= 3 && name.contains(" " + Text.key(c.name()) + " ")).findFirst();

            if (character.isEmpty()) {
                // Not guessed at a character: shown on the spex page, for an editor to move
                images.add(of("section", OTHER_IMAGES, "file", proposal.file(sketch.file().sha256(), sketch.file().path(), sketch.file().name()),
                        "_note", "a sketch that names no character of the spex"));
            } else {
                characterImages.computeIfAbsent(character.get().row(), r -> new ArrayList<>())
                        .add(of("kind", sketch.kind(), "file", proposal.file(sketch.file().sha256(), sketch.file().path(), sketch.file().name())));
            }
        }
        put(page, "facts", facts);
        put(page, "images", images);
        if (page.size() > 2) {
            proposal.add(group, "pages", page);
        }
        for (int i = 0; i < characters.size(); i++) {
            final CharacterRow character = characters.get(i);

            proposal.add(group, "characters", of("sourceKey", "archive:" + folder + "/Karaktärer/" + character.row(), "spexId", spexId,
                    "name", character.name(), "description", character.description(), "position", i + 1,
                    "images", characterImages.get(character.row())));
        }
    }

    private void numbers(final Proposal.Builder proposal, final Group group, final String folder, final String spexId) {
        int position = 0;
        // Some sheets count from 0 (the overture): Spexipedia counts from 1, so every number moves up one
        final int shift = spexData.numbers(folder).stream().anyMatch(n -> n.position() != null && n.position() == 0) ? 1 : 0;

        for (final NumberRow number : spexData.numbers(folder)) {
            position = number.position() != null ? number.position() + shift : position + 1;

            final Map<String, Object> record = of("sourceKey", SpexData.numberKey(folder, number), "spexId", spexId,
                    "position", position, "title", number.title().isBlank() ? "Nummer " + position : number.title());
            final List<Map<String, Object>> credits = new ArrayList<>();

            number.fields().forEach((field, value) -> put(record, field, value));
            // The composer of a borrowed melody (Mozart, Taube, "Trad.") is not a spexare: Spexipedia keeps the name as it is,
            // instead of leaving it unresolved for an editor, and does not take it for a spexare of that nickname
            final String original = number.fields().get("originalTitle");
            final boolean borrowed = original != null && !original.isBlank() && !"original".equalsIgnoreCase(original.strip());

            number.credits().forEach((kind, names) -> names.forEach(name -> {
                final Map<String, Object> credit = of("kind", kind, "name", name);

                if (borrowed && "Musik".equalsIgnoreCase(kind)) {
                    credit.put("outsideFgv", Boolean.TRUE);
                }
                credits.add(credit);
            }));
            put(record, "credits", credits);
            if (number.title().isBlank()) {
                record.put("_note", "no title in the spreadsheet");
            }
            proposal.add(group, "numbers", record);
        }
    }

}
