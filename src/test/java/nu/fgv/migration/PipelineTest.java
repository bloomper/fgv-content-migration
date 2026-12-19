package nu.fgv.migration;

import nu.fgv.migration.apps.Applier;
import nu.fgv.migration.apps.Apps;
import nu.fgv.migration.apps.Kinds;
import nu.fgv.migration.apps.SpexCatalog;
import nu.fgv.migration.archive.Inventory;
import nu.fgv.migration.propose.ArchivePlacer;
import nu.fgv.migration.propose.MediaProposers;
import nu.fgv.migration.propose.NumberMatcher;
import nu.fgv.migration.propose.Proposal;
import nu.fgv.migration.propose.SpexData;
import nu.fgv.migration.propose.SpexarkivetProposer;
import nu.fgv.migration.propose.SongRegister;
import nu.fgv.migration.propose.SpexipediaProposer;
import nu.fgv.migration.wiki.WikiClient;
import nu.fgv.migration.wiki.WikiProposer;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Inventory, the archive's proposals and apply, over a small archive and applications that answer from memory.
 */
class PipelineTest {

    private static final String SPEX = "0190a000-0000-7000-8000-000000000001";
    private static final String MONTGOMERY = "1987 Montgomery";

    @TempDir
    Path archive;
    @TempDir
    Path work;

    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Map<String, Object>> sent = new ArrayList<>();
    private final List<String> uploads = new ArrayList<>();
    private MigrationProperties properties;
    private Inventory inventory;
    private Applier applier;
    private SpexipediaProposer spexipedia;
    private SpexarkivetProposer spexarkivet;
    private MediaProposers media;
    private SongRegister register;
    private WikiProposer wiki;

    /** The applications: Spexipedia's spex and every app's kinds; importBatch creates everything it gets. */
    private final class FakeApps extends Apps {

        FakeApps() {
            super(properties, json);
        }

        @Override
        @SuppressWarnings("unchecked")
        public JsonNode graphql(final String app, final String query, final Map<String, Object> variables) {
            if (query.contains("spexAll")) {
                return json.readTree("""
                        {"spexAll": [{"id": "%s", "year": "1987", "title": "Montgomery", "revival": false, "parent": null},
                                {"id": "0190a000-0000-7000-8000-000000000002", "year": "1990", "title": "Gagarin", "revival": false, "parent": null}]}""".formatted(SPEX));
            }
            if (query.contains("importBatch")) {
                sent.add(Map.of("app", app, "input", variables.get("input")));

                final List<Map<String, Object>> items = new ArrayList<>();

                ((Map<String, Object>) variables.get("input")).forEach((list, value) -> {
                    if (value instanceof List<?> records) {
                        records.forEach(r -> {
                            final Map<String, Object> record = (Map<String, Object>) r;

                        items.add(Map.of("kind", list, "sourceKey", record.get("sourceKey"), "id", "id-" + items.size(), "outcome", "CREATED",
                                "warnings", List.of()));
                        });
                    }
                });
                return json.valueToTree(Map.of("importBatch", Map.of("items", items)));
            }

            final String kinds = query.contains("000000000703") ? "Fond" : query.contains("CHARACTER") ? "Skiss:skisser"
                    : query.contains("videoKinds") ? "Föreställning,Buskföreställning:busk" : query.contains("documentKinds") ? "Manus,Program,Synopsis"
                    : app.equals("spexify") ? "Föreställning,Studio:internskiva" : "Föreställning,Repetition:rephelg,Övrigt";
            final List<Map<String, Object>> list = new ArrayList<>();

            for (final String kind : kinds.split(",")) {
                final String[] parts = kind.split(":");

                list.add(Map.of("nameSv", parts[0], "nameEn", parts[0], "aliases", parts.length > 1 ? List.of(parts[1]) : List.of()));
            }
            return json.valueToTree(Map.of("kinds", list));
        }

        @Override
        public boolean upload(final String app, final String sha256, final Path file) {
            uploads.add(app + ":" + archive.relativize(file));
            return true;
        }
    }

    private void file(final String path, final String content) throws Exception {
        final Path file = archive.resolve(path);

        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void sheet(final String path, final String... rows) throws Exception {
        namedSheet(path, "Blad1", rows);
    }

    private void namedSheet(final String path, final String name, final String... rows) throws Exception {
        final Path file = archive.resolve(path);

        Files.createDirectories(file.getParent());
        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(file)) {
            final var sheet = workbook.createSheet(name);

            for (int r = 0; r < rows.length; r++) {
                final String[] cells = rows[r].split("\\|", -1);
                final var row = sheet.createRow(r);

                for (int c = 0; c < cells.length; c++) {
                    row.createCell(c).setCellValue(cells[c]);
                }
            }
            workbook.write(out);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        properties = new MigrationProperties(archive, work, "", "fgv-content-migration", "", Map.of(), "", 0.82, 3);

        final Rules rules = new Rules(properties);
        final Apps apps = new FakeApps();
        final Kinds kinds = new Kinds(apps);
        final SpexCatalog catalog = new SpexCatalog(apps, rules, properties);

        inventory = new Inventory(properties);

        final ArchivePlacer placer = new ArchivePlacer(inventory, rules, kinds, catalog);
        final SpexData spexData = new SpexData(placer, rules, properties);

        spexipedia = new SpexipediaProposer(placer, spexData, rules, properties);
        spexarkivet = new SpexarkivetProposer(placer, spexData, properties, rules);
        media = new MediaProposers(placer, catalog, spexData, rules, properties);
        applier = new Applier(properties, apps, json);

        final String m = MONTGOMERY + "/";

        sheet(m + "Allmänt/Information - " + MONTGOMERY + ".xlsx", "Fält|Värde", "Spexgeneration|Nya spexet",
                "Spexbeskrivning - kort|Ett spex om en general", "Rebus - Lösning|Berget Monte och Gomery", "Affisch|");
        sheet(m + "Musik/Översikt/Primär Musik - Översikt/Musik - " + MONTGOMERY + ".xlsx",
                "Ordning|Titel|Typ|Originalsång|Kompositör|Textförfattare", "1.0|Entré|sång|Yesterday|Lennon och McCartney|Pelle",
                "2.0|Finalen|Final|||");
        sheet(m + "Karaktärer/Karaktärsbeskrivningar/Primär Karaktärsbeskrivningar/Karaktärer.xlsx", "Roll|Beskrivning", "Montgomery|En general");
        file(m + "Karaktärer/Skisser/Primär Skisser/Montgomery skiss.jpg", "sketch");
        file(m + "Affisch/Primär Affisch/" + MONTGOMERY + " - Affisch.jpg", "poster");
        file(m + "Affisch/Övrigt/" + MONTGOMERY + " - Affisch.jpg", "poster");
        file(m + "Allmänt/Budget.xlsx", "budget");
        file(m + "Musik/Ljudinspelning/Primär Ljudinspelning/01 Entré.mp3", "song 1");
        file(m + "Musik/Ljudinspelning/Primär Ljudinspelning/02 Finalen.mp3", "song 2");
        file(m + "Musik/Arrangemang/Primär Arrangemang/01 Entré - partitur.pdf", "score");
        file(m + "Manus/Primär Manus/Manus " + MONTGOMERY + ".pdf", "manus");
        file(m + "Videoinspelning/Buskföreställning/akt1.mp4", "video 1");
        file(m + "Videoinspelning/Buskföreställning/akt2.mp4", "video 2");
        file(m + "Bilder/Övrigt/Rephelg 2/IMG_1.jpg", "photo");
        file("1998 Okänt/Affisch/Primär Affisch/x.jpg", "unknown spex");
        file("3. Sångböcker/Sånghäfte_2001.pdf", "songbook");
        file("1. Synopsis/Ansgar/Ansgar v1.pdf", "synopsis 1");
        file("1. Synopsis/Ansgar/Ansgar v2.pdf", "synopsis 2");
        namedSheet("0. Allt samlat/Spexlåtregister.xlsx", "Den gamla varianten sedan 2004",
                "spexÅr|Skivnamn|Skivid|Skivindex|Spexindex|Titel|Orginalsång|Ur|Kompositör etc.|Arrangör|Textförfattare|Spex|Första strofen|Finns i spexbok",
                "1987.0|Montgomery|clp-019|1.0|1.0|Entré||||||Montgomery||6t",
                "1987.0|Montgomeryskivan|cep-001|1.0|2.0|Finalen||||||Montgomery||");
        inventory.run();
        register = new SongRegister(placer, spexData, inventory, rules, properties);
        wiki = new WikiProposer(new WikiClient(properties, json), catalog, rules, register);
    }

    private static List<String> keys(final Proposal proposal, final String list) {
        return proposal.groups().stream().flatMap(g -> g.records().getOrDefault(list, List.of()).stream())
                .map(r -> String.valueOf(r.get("sourceKey"))).toList();
    }

    private static Map<String, Object> record(final Proposal proposal, final String list, final int i) {
        return proposal.groups().stream().flatMap(g -> g.records().getOrDefault(list, List.of()).stream()).toList().get(i);
    }

    @Test
    void aDocumentOfFgvsOwnHasNoSpex() {
        final Proposal proposal = spexarkivet.propose();

        assertThat(proposal.groups()).filteredOn(g -> g.key().equals("3. Sångböcker")).singleElement()
                .satisfies(g -> assertThat(g.skip()).isNull())
                .satisfies(g -> assertThat(g.records().get("documents")).singleElement()
                        .satisfies(d -> assertThat(d).doesNotContainKey("spexId").containsEntry("kind", "Sångbok").containsEntry("title", "Sånghäfte_2001")))
                // The version of a document made of one file has a key of its own: the archive keeps one kind per key
                .satisfies(g -> assertThat(g.records().get("documentVersions")).singleElement()
                        .satisfies(v -> assertThat(v).containsEntry("sourceKey", "archive:3. Sångböcker/Sånghäfte_2001.pdf#version")
                                .containsEntry("parentSourceKey", "archive:3. Sångböcker/Sånghäfte_2001.pdf")));
        // Two versions of one synopsis of a spex never staged
        assertThat(proposal.groups()).filteredOn(g -> g.key().equals("1. Synopsis/Ansgar")).singleElement()
                .satisfies(g -> assertThat(g.records().get("documents")).singleElement().satisfies(d -> assertThat(d).containsEntry("title", "Ansgar")))
                .satisfies(g -> assertThat(g.records().get("documentVersions")).hasSize(2));
    }

    @Test
    void theSongRegisterLinksTracksToNumbersAndGivesTheSpexBooks() throws Exception {
        Files.createDirectories(work.resolve("wiki"));
        Files.writeString(work.resolve("wiki/pages.json"), json.writeValueAsString(List.of(Map.of("ns", 0, "title", "Montgomery - CLP 019",
                "categories", List.of(), "text", """
                        {{Infobox skiva
                        |skivnamn=Montgomery - CLP 019
                        }}
                        == Spårlista ==
                        {|
                        |1||Entré
                        |-
                        |2||Finalen
                        |}"""))));

        final WikiProposer.Proposals proposals = wiki.proposeAll();
        // Records are Spexify's: albums of its discography, their tracks waiting for audio and linked to numbers
        final Proposal spexify = proposals.spexify();
        final Map<String, Object> track = spexify.groups().stream().flatMap(g -> g.records().getOrDefault("tracks", List.of()).stream())
                .filter(r -> "wiki:Montgomery - CLP 019/1".equals(r.get("sourceKey"))).findFirst().orElseThrow();

        assertThat(spexify.app()).isEqualTo("spexify");
        assertThat(track).containsEntry("albumSourceKey", "wiki:Montgomery - CLP 019").containsEntry("trackNumber", 1)
                .containsEntry("numberId", "ref:spexipedia:archive:1987 Montgomery/Musik/1").doesNotContainKey("file");
        assertThat(keys(spexify, "albums")).contains("wiki:Montgomery - CLP 019", "register:cep1").doesNotContain("register:spexbok:6");
        assertThat(spexify.groups().stream().flatMap(g -> g.records().getOrDefault("albums", List.of()).stream())
                .filter(r -> "wiki:Montgomery - CLP 019".equals(r.get("sourceKey"))).findFirst().orElseThrow())
                .containsEntry("catalogueNumber", "CLP 019").containsEntry("kind", "skiva");
        // Spexipedia keeps no records or books
        assertThat(proposals.spexipedia().lists()).doesNotContain("recordings", "books");
        // A spex book is printed, not a recording: a book of Spexarkivet, its songs the numbers
        final Proposal archive = proposals.archive();

        assertThat(archive.app()).isEqualTo("archive");
        assertThat(keys(archive, "documents")).contains("register:spexbok:6");
        assertThat(archive.groups()).filteredOn(g -> g.key().equals("Spexbok VI")).singleElement()
                .satisfies(g -> assertThat(g.records().get("documents").getFirst()).containsEntry("title", "Chalmersspex VI")
                        .containsEntry("volume", 6).containsEntry("kind", "Spexbok").containsKey("songs").doesNotContainKey("medium"));
    }

    @Test
    void spexipediaGetsTheSpreadsheetsAndImages() throws Exception {
        final Proposal proposal = spexipedia.propose();

        assertThat(record(proposal, "pages", 0)).containsEntry("spexId", SPEX).doesNotContainKey("generation")
                .containsEntry("shortDescription", "Ett spex om en general")
                .containsEntry("rebusSolutionText", "Berget Monte och Gomery").containsKey("poster");
        assertThat(keys(proposal, "numbers")).containsExactly("archive:1987 Montgomery/Musik/1", "archive:1987 Montgomery/Musik/2");
        assertThat(record(proposal, "numbers", 0)).containsEntry("kind", "sång").containsEntry("originalTitle", "Yesterday")
                .containsEntry("credits", List.of(Map.of("kind", "Musik", "name", "Lennon", "outsideFgv", true), Map.of("kind", "Musik", "name", "McCartney", "outsideFgv", true),
                        Map.of("kind", "Text", "name", "Pelle")));
        assertThat(record(proposal, "characters", 0)).containsEntry("name", "Montgomery").containsKey("images");
        // The folder of a spex Spexipedia does not have is proposed, but not sent until someone matches it
        assertThat(proposal.groups()).filteredOn(g -> g.key().equals("1998 Okänt")).singleElement()
                .satisfies(g -> assertThat(g.skip()).isTrue());
    }

    @Test
    void theOtherApplicationsReferToSpexipediasNumbers() throws Exception {
        final Proposal spexify = media.spexify();

        assertThat(record(spexify, "albums", 0)).containsEntry("kind", "Föreställning").containsEntry("title", "Montgomery 1987")
                .containsEntry("spexIds", List.of(SPEX));
        assertThat(record(spexify, "tracks", 0)).containsEntry("numberId", "ref:spexipedia:archive:1987 Montgomery/Musik/1")
                .containsEntry("trackNumber", 1).containsEntry("title", "Entré");

        final Proposal archive = spexarkivet.propose();

        assertThat(keys(archive, "documents")).contains("archive:1987 Montgomery/Manus");
        assertThat(record(archive, "arrangements", 0)).containsEntry("numberId", "ref:spexipedia:archive:1987 Montgomery/Musik/1");

        final Proposal spexflix = media.spexflix();

        assertThat(record(spexflix, "videos", 0)).containsEntry("kind", "Buskföreställning");
        assertThat(record(spexflix, "collections", 0)).containsEntry("videoSourceKeys",
                List.of("archive:1987 Montgomery/Videoinspelning/Buskföreställning/akt1.mp4", "archive:1987 Montgomery/Videoinspelning/Buskföreställning/akt2.mp4"));

        final Proposal spexgram = media.spexgram();

        assertThat(record(spexgram, "albums", 0)).containsEntry("kind", "Repetition").containsEntry("title", "Montgomery 1987 – Rephelg 2");
    }

    @Test
    void aFolderThatMixesNumberedAndUnnumberedRecordingsOnlyGivesTheNumberedOnes() throws Exception {
        final String folder = MONTGOMERY + "/Musik/Ljudinspelning/Övrigt/Internskiva/";

        file(folder + "1. Entré.mp3", "a");
        file(folder + "2. Finalen.mp3", "b");
        file(folder + "2. Finalen (annan tagning).mp3", "b2");
        file(folder + "Finalen_master.mp3", "c");
        inventory.run();

        final Proposal spexify = media.spexify();
        final String album = "archive:" + MONTGOMERY + "/Musik/Ljudinspelning/Övrigt/Internskiva";

        assertThat(spexify.groups().stream().flatMap(g -> g.records().getOrDefault("tracks", List.of()).stream())
                .filter(t -> album.equals(t.get("albumSourceKey"))))
                .extracting(t -> t.get("trackNumber") + " " + t.get("title")).containsExactly("1 Entré", "2 Finalen");
        assertThat(spexify.unplaced()).filteredOn(u -> u.path().startsWith(folder))
                .extracting(Proposal.Unplaced::path)
                .containsExactlyInAnyOrder(folder + "Finalen_master.mp3", folder + "2. Finalen (annan tagning).mp3");
        assertThat(spexify.unplaced()).filteredOn(u -> u.path().endsWith("Finalen_master.mp3"))
                .singleElement().satisfies(u -> assertThat(u.why()).startsWith("not migrated").contains("mixes 3 numbered and 1 unnumbered"));
    }

    @Test
    void theSpexInAFileNameIsNotATrackNumber() throws Exception {
        final String folder = MONTGOMERY + "/Musik/Ljudinspelning/Övrigt/Inspelning/";

        file(folder + MONTGOMERY + " - 2 Finalen.mp3", "b");
        file(folder + MONTGOMERY + " - 1 Entré.mp3", "a");
        file(folder + MONTGOMERY + " - 3 Extra.mp3", "c");
        inventory.run();

        final String album = "archive:" + MONTGOMERY + "/Musik/Ljudinspelning/Övrigt/Inspelning";

        assertThat(media.spexify().groups().stream().flatMap(g -> g.records().getOrDefault("tracks", List.of()).stream())
                .filter(t -> album.equals(t.get("albumSourceKey"))))
                .extracting(t -> t.get("trackNumber") + " " + t.get("title")).containsExactly("1 Entré", "2 Finalen", "3 Extra");
        assertThat(NumberMatcher.withoutSpex("1995 Snorre - 10 Blåsblues", "1995 Snorre")).isEqualTo("10 Blåsblues");
        assertThat(NumberMatcher.withoutSpex("1995 Snorre2", "1995 Snorre")).isEqualTo("1995 Snorre2");
        assertThat(NumberMatcher.withoutSpex("1995 Snorre", "1995 Snorre")).isEqualTo("1995 Snorre");
    }

    @Test
    void videosAreTitledByWhatTheirNamesSayAndAFileNamedForAnotherSpexGoesWithIt() throws Exception {
        final String folder = MONTGOMERY + "/Videoinspelning/Föreställning/";

        file(folder + "1987_Montgomery_prolog.mp4", "m1");
        file(folder + "1987_Montgomery_final.mp4", "m2");
        // Stored in this spex's folder, but it is Gagarin's
        file(folder + "1990_Gagarin_akt2.mp4", "g2");
        file(MONTGOMERY + "/Videoinspelning/Buskföreställning/IMG_0001.MOV", "c1");
        inventory.run();

        final Proposal spexflix = media.spexflix();
        final var videos = spexflix.groups().stream().flatMap(g -> g.records().getOrDefault("videos", List.of()).stream()).toList();

        assertThat(videos).filteredOn(v -> String.valueOf(v.get("sourceKey")).endsWith("1987_Montgomery_prolog.mp4"))
                .singleElement().satisfies(v -> assertThat(v.get("title")).isEqualTo("Montgomery 1987 – Prolog"));
        assertThat(videos).filteredOn(v -> String.valueOf(v.get("sourceKey")).endsWith("IMG_0001.MOV"))
                .singleElement().satisfies(v -> assertThat(String.valueOf(v.get("title"))).startsWith("Montgomery 1987 – ").doesNotContain("IMG"));
        // The Gagarin file goes with Gagarin, and says so
        assertThat(videos).filteredOn(v -> String.valueOf(v.get("sourceKey")).endsWith("1990_Gagarin_akt2.mp4"))
                .singleElement().satisfies(v -> {
                    assertThat(v.get("title")).isEqualTo("Gagarin 1990 – Akt 2");
                    assertThat(v.get("spexIds")).isEqualTo(List.of("0190a000-0000-7000-8000-000000000002"));
                    assertThat(String.valueOf(v.get("_note"))).contains("named for Gagarin 1990");
                });
        // The collection of the folder does not hold the video that went to another spex
        assertThat(spexflix.groups().stream().flatMap(g -> g.records().getOrDefault("collections", List.of()).stream())
                .filter(c -> String.valueOf(c.get("sourceKey")).endsWith("Föreställning")).findFirst().orElseThrow().get("videoSourceKeys"))
                .isEqualTo(List.of("archive:" + folder + "1987_Montgomery_final.mp4", "archive:" + folder + "1987_Montgomery_prolog.mp4"));
    }

    @Test
    void aSmallFolderOfNoParticularKindIsNotAnAlbum() throws Exception {
        final String loose = MONTGOMERY + "/Musik/Ljudinspelning/Övrigt/Ljudfiler explosion/";
        final String skivan = MONTGOMERY + "/Musik/Ljudinspelning/Övrigt/Internskiva/";

        file(loose + "boom.mp3", "a");
        file(loose + "crash.mp3", "b");
        file(skivan + "1 Entré.mp3", "c");
        inventory.run();

        final Proposal spexify = media.spexify();

        assertThat(spexify.unplaced()).filteredOn(u -> u.path().startsWith(loose)).hasSize(2)
                .allSatisfy(u -> assertThat(u.why()).startsWith("not migrated").contains("only 2 recordings"));
        assertThat(keys(spexify, "albums")).doesNotContain("archive:" + loose.replaceAll("/$", ""));
    }

    @Test
    void aFolderWithNoNumbersGetsTrackNumbersInTheOrderOfTheSpreadsheet() throws Exception {
        final String folder = MONTGOMERY + "/Musik/Ljudinspelning/Övrigt/Skivan/";

        file(folder + "Finalen.mp3", "b");
        file(folder + "Entré.mp3", "a");
        file(folder + "Okänd låt.mp3", "z");
        inventory.run();

        final String album = "archive:" + MONTGOMERY + "/Musik/Ljudinspelning/Övrigt/Skivan";

        assertThat(media.spexify().groups().stream().flatMap(g -> g.records().getOrDefault("tracks", List.of()).stream())
                .filter(t -> album.equals(t.get("albumSourceKey"))))
                .extracting(t -> t.get("trackNumber") + " " + t.get("title")).containsExactly("1 Entré", "2 Finalen", "3 Okänd låt");
    }

    @Test
    void aSheetThatCountsFromZeroIsShiftedToStartAtOne() throws Exception {
        sheet(MONTGOMERY + "/Musik/Översikt/Primär Musik - Översikt/Musik - " + MONTGOMERY + ".xlsx",
                "Ordning|Titel|Typ", "0.0|Festouvertyr|sång", "1.0|Entré|sång", "2.0|Finalen|Final");
        inventory.run();

        assertThat(spexipedia.propose().groups().stream().flatMap(g -> g.records().getOrDefault("numbers", List.of()).stream())
                .map(n -> n.get("position") + " " + n.get("title")))
                .containsExactly("1 Festouvertyr", "2 Entré", "3 Finalen");
    }

    @Test
    void applyWaitsForReferencesAndRemembersIds() throws Exception {
        applier.save(media.spexify());
        applier.apply("spexify", false);

        // Without Spexipedia's ids the tracks wait; the album goes
        assertThat(sent).singleElement().satisfies(batch -> assertThat(batch.toString()).contains("albums").doesNotContain("tracks"));

        applier.save(spexipedia.propose());
        applier.apply("spexipedia", false);
        sent.clear();
        applier.apply("spexify", true);

        assertThat(sent).singleElement().satisfies(batch -> assertThat(batch.toString()).contains("tracks").doesNotContain("ref:"));
        assertThat(uploads).contains("spexify:1987 Montgomery/Musik/Ljudinspelning/Primär Ljudinspelning/01 Entré.mp3");
        assertThat(Files.readString(work.resolve("ids/spexipedia.json"))).contains("archive:1987 Montgomery/Musik/1");
    }
}
