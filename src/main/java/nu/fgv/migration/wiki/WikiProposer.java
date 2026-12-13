package nu.fgv.migration.wiki;

import nu.fgv.migration.Rules;
import nu.fgv.migration.Text;
import nu.fgv.migration.apps.SpexCatalog;
import nu.fgv.migration.apps.SpexCatalog.SpexMatch;
import nu.fgv.migration.propose.Proposal;
import nu.fgv.migration.propose.Proposal.Group;
import nu.fgv.migration.propose.SongRegister;
import nu.fgv.migration.propose.SongRegister.Entry;
import nu.fgv.migration.propose.SpexData;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import nu.fgv.migration.wiki.WikiClient.Page;
import nu.fgv.migration.wiki.WikiClient.WikiFile;
import nu.fgv.migration.wiki.Wikitext.Template;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static nu.fgv.migration.propose.Records.match;
import static nu.fgv.migration.propose.Records.of;
import static nu.fgv.migration.propose.Records.put;

/**
 * Spexipedia from the old MediaWiki (content-import.md, 6.2, step 3). A page with {@code {{Infobox spex}}} gives facts
 * of its spex's page; one with {@code {{Infobox skiva}}} a recording with its tracks and cover; every other page an
 * article in Markdown with its categories and images; category pages nested categories. Every old title gets a
 * redirect to where its content went, so links to the old wiki keep working.
 */
@Component
public class WikiProposer {

    private static final Logger log = LoggerFactory.getLogger(WikiProposer.class);
    private static final Pattern CATALOGUE = Pattern.compile("^(.*?)\\s+-\\s+([A-ZÅÄÖ]{2,6}\\s*[\\d][\\d/ -]*[a-z]?)$");
    private static final Pattern SIDE = Pattern.compile("(?i)'*\\s*(?:(?:sid|sida|side|skiva)\\s+(\\S+?)|([a-z]{2,5}-\\d{3}))'*\\s*$");
    private static final Pattern DISC = Pattern.compile("(?i)(?:cd|disc)\\s*(\\d+)");
    private static final String SPEXIFY_ONLY = "spexify-only";
    /** The most spex a Spexify album can be about (its CatalogService.MAX_SPEX). */
    static final int ALBUM_SPEX = 20;
    private static final String HEADING ="(?i)nr|titel|låt|spex|#";
    private static final Pattern LINK =Pattern.compile("\\[\\[([^\\]|#]+)(?:#[^\\]|]*)?(?:\\|([^\\]]+))?]]");
    private static final Pattern DATE_NAMED = Pattern.compile("(?i)(\\d{1,2})\\s+(januari|februari|mars|april|maj|juni|juli|augusti|september|oktober|november|december)\\s+((?:19|20)\\d\\d)");
    private static final Pattern DATE_SLASH = Pattern.compile("(\\d{1,2})/(\\d{1,2})\\s*-?\\s*((?:19|20)\\d\\d)");
    private static final Pattern DATE_ISO = Pattern.compile("((?:19|20)\\d\\d)-(\\d\\d)-(\\d\\d)");
    private static final Pattern YEAR = Pattern.compile("(?<!\\d)((?:19|20)\\d\\d)(?!\\d)");
    /** A number of performances that says nothing more: "12", "12 st", "1st", "12 st." */
    private static final Pattern PERFORMANCES = Pattern.compile("(?i)(\\d{1,5})\\s*(?:st\\.?)?");
    private static final Pattern FIRST_NUMBER = Pattern.compile("\\d{1,5}");
    private static final List<String> MONTHS = List.of("januari", "februari", "mars", "april", "maj", "juni", "juli", "augusti",
            "september", "oktober", "november", "december");

    private final WikiClient wiki;
    private final SpexCatalog catalog;
    private final Rules rules;
    private final @Nullable SongRegister register;
    private final Set<String> registerRecords = new LinkedHashSet<>();

    public WikiProposer(final WikiClient wiki, final SpexCatalog catalog, final Rules rules) {
        this(wiki, catalog, rules, null);
    }

    /**
     * @param register the song register: which number each record track is, and the records and spex books the wiki
     *                 has no page for
     */
    @Autowired
    public WikiProposer(final WikiClient wiki, final SpexCatalog catalog, final Rules rules, final @Nullable SongRegister register) {
        this.wiki = wiki;
        this.catalog = catalog;
        this.rules = rules;
        this.register = register;
    }

    /**
     * What the old wiki and the song register give each application (fgv-infra-deploy docs/data-ownership.md): spex
     * pages, articles, categories and redirects to Spexipedia; records (the wiki's record pages and the register's
     * records) to Spexify, as albums of its discography whose tracks wait for their audio; the spex books to Spexarkivet.
     */
    public record Proposals(Proposal spexipedia, Proposal spexify, Proposal archive) {
    }

    private Proposal.@Nullable Builder discography;
    private Proposal.@Nullable Builder books;
    private @Nullable Proposals proposed;

    /** The Spexipedia part: spex pages, articles, categories and redirects. */
    public Proposal propose() throws IOException {
        return proposeAll().spexipedia();
    }

    /** All three proposals, made once per run. */
    public synchronized Proposals proposeAll() throws IOException {
        if (proposed == null) {
            proposed = make();
        }
        return proposed;
    }

    private Proposals make() throws IOException {
        final Proposal.Builder proposal = Proposal.builder("spexipedia", "spexipedia-wiki", "articleCategories", "pages", "articles", "redirects");

        discography = Proposal.builder("spexify", "spexify-wiki", "albums", "tracks");
        books = Proposal.builder("archive", "archive-wiki", "documents");
        final List<Page> pages = wiki.pages();
        final Map<String, Page> byTitle = new HashMap<>();
        final Map<String, String> spexPaths = new HashMap<>();
        final Map<String, String> targets = new HashMap<>();
        final Set<String> categories = new LinkedHashSet<>();

        pages.forEach(page -> byTitle.put(Text.key(page.title()), page));

        // First the spex pages, so links to them in articles go to the spex page
        for (final Page page : pages) {
            infobox(page, "infobox spex").ifPresent(box -> {
                final SpexMatch spex = catalog.folder(spexFolder(box));

                spex.spex().ifPresent(s -> spexPaths.put(Text.key(page.title()), "/spex/" + s.id()));
            });
        }
        for (final Page page : pages) {
            if (page.ns() == 14) {
                final String name = page.title().replaceFirst("^[^:]+:", "");

                categories.add(name);
                proposal.add(proposal.group("Kategori:" + name, match("exact", 1, "category page")), "articleCategories",
                        of("sourceKey", "wiki:Kategori:" + name, "name", name,
                                "description", Text.blankToNull(markdown(proposal, page, spexPaths, new ArrayList<>())),
                                "parents", page.categories()));
                continue;
            }
            if (Wikitext.redirect(page.text()).isPresent()) {
                continue;
            }

            final Optional<Template> spexBox = infobox(page, "infobox spex");
            final Optional<Template> recordBox = infobox(page, "infobox skiva");

            if (spexBox.isPresent()) {
                spexPage(proposal, page, spexBox.get(), spexPaths, targets);
            } else if (recordBox.isPresent()) {
                recording(proposal, page, recordBox.get(), byTitle, spexPaths, targets);
            } else {
                article(proposal, page, spexPaths, targets);
            }
            page.categories().stream().filter(c -> !categories.contains(c)).forEach(categories::add);
        }

        // Categories pages name without having a page of their own
        for (final String name : categories) {
            if (pages.stream().noneMatch(p -> p.ns() == 14 && p.title().replaceFirst("^[^:]+:", "").equals(name))) {
                proposal.add(proposal.group("Kategori:" + name, match("exact", 1, "category without a page")), "articleCategories",
                        of("sourceKey", "wiki:Kategori:" + name, "name", name));
            }
        }
        redirects(proposal, pages, targets);
        if (register != null) {
            registerRecords();
            spexBooks();
        }
        return new Proposals(proposal.build(), Objects.requireNonNull(discography).build(), Objects.requireNonNull(books).build());
    }

    /**
     * A record as an album of Spexify's discography (Spexipedia's spec, 4.4): the catalogue number, medium, dates and
     * covers, and its tracks without audio, each linked to its number; an album of the same recording made from the
     * archive's audio files is merged into it by an editor.
     */
    private void addRecord(final String groupKey, final Map<String, Object> match, final Map<String, Object> record) {
        final Proposal.Builder target = Objects.requireNonNull(discography);
        final Group group = target.group(groupKey, match);
        final String key = (String) record.get("sourceKey");
        @SuppressWarnings("unchecked")
        final List<Map<String, Object>> tracks = (List<Map<String, Object>>) record.getOrDefault("tracks", List.of());
        final List<SpexCatalog.Spex> spex = albumSpex(byId((String) record.get("spexId")),
                tracks.stream().map(t -> (String) t.get("_spexFolder")).filter(Objects::nonNull)
                        .map(f -> catalog.folder(f).spex()).flatMap(Optional::stream).toList());
        final List<Map<String, Object>> discs = spex.size() > ALBUM_SPEX ? discs(record) : List.of();

        if (!discs.isEmpty()) {
            // A box of more spex than an album can have (Pärlor och flugor, 50 years of spex) arrives as its discs
            discs.forEach(disc -> addRecord(groupKey, match, disc));
            return;
        }
        // Spexify takes a track's number only from a spex of its album, so a compilation is about every spex it has
        // numbers of, and of the kind Samlingsalbum, as is a record that says it is one (Samlings-LP III) and a record of
        // no spex (Jubelspår, Innanför västarna): a spex's own record names its spex
        final boolean compilation = families(spex) != 1 ||String.valueOf(record.get("title")).toLowerCase(Locale.ROOT).contains("samling")
                || groupKey.toLowerCase(Locale.ROOT).contains("samling");
        final Map<String, Object> album = of("sourceKey", key, "kind", compilation ? "samlingsalbum" : "skiva",
                "title", record.get("title"), "catalogueNumber", record.get("catalogueNumber"));

        if (!spex.isEmpty()) {
            album.put("spexIds", spex.stream().map(s -> s.id().toString()).toList());
        }
        for (final String field : List.of("medium", "released", "recorded", "description", "_source", "_box")) {
            put(album, field, record.get(field));
        }
        put(album, "cover", record.get("front"));
        put(album, "backCover", record.get("back"));
        Optional.ofNullable((String) record.get("released")).flatMap(r -> year(r)).ifPresent(y -> album.put("year", Integer.valueOf(y)));
        album.put("_note", "From the old wiki or the song register; merge it with an album of the same recording from the archive's audio, if there is one");
        target.add(group, "albums", album);

        for (int i = 0; i < tracks.size(); i++) {
            final Map<String, Object> track = new LinkedHashMap<>(tracks.get(i));
            final Map<String, Object> out = of("sourceKey", key + "/" + (i + 1), "albumSourceKey", key, "trackNumber", i + 1,
                    "title", track.get("title"));

            put(out, "side", track.get("side"));
            put(out, "numberId", track.get("numberId"));
            put(out, "_number", track.get("_number"));
            target.add(group, "tracks", out);
        }
    }

    /**
     * A box's discs as records of their own, when its catalogue number names one record per disc ({@code CSCD 001-005})
     * and its tracks are on discs {@code cd1} … of those; else none.
     */
    static List<Map<String, Object>> discs(final Map<String, Object> record) {
        final List<String> catalogues = catalogueNumbers(String.valueOf(record.get("catalogueNumber")));
        @SuppressWarnings("unchecked")
        final List<Map<String, Object>> tracks = (List<Map<String, Object>>) record.getOrDefault("tracks", List.of());
        final Map<Integer, List<Map<String, Object>>> byDisc = new java.util.TreeMap<>();

        for (final Map<String, Object> track : tracks) {
            final Matcher disc = DISC.matcher(String.valueOf(track.get("side")));

            if (!disc.matches() || Integer.parseInt(disc.group(1)) < 1 || Integer.parseInt(disc.group(1)) > catalogues.size()) {
                return List.of();
            }

            final Map<String, Object> onDisc = new LinkedHashMap<>(track);

            onDisc.remove("side");
            byDisc.computeIfAbsent(Integer.parseInt(disc.group(1)), d -> new ArrayList<>()).add(onDisc);
        }
        if (catalogues.size() < 2 || byDisc.size() < 2) {
            return List.of();
        }

        final List<Map<String, Object>> discs = new ArrayList<>();

        byDisc.forEach((n, onDisc) -> {
            final Map<String, Object> disc = new LinkedHashMap<>(record);

            disc.put("sourceKey", record.get("sourceKey") + "/cd" + n);
            disc.put("title", record.get("title") + " (CD " + n + ")");
            disc.put("catalogueNumber", catalogues.get(n - 1));
            disc.put("medium", "CD");
            disc.put("tracks", onDisc);
            disc.put("_box", record.get("catalogueNumber") + ", disc " + n + " of " + catalogues.size());
            discs.add(disc);
        });
        return discs;
    }

    private SpexCatalog.@Nullable Spex byId(final @Nullable String id) {
        return id == null ? null : catalog.all().stream().filter(s -> s.id().toString().equals(id)).findFirst().orElse(null);
    }

    /**
     * The spex an album is about: its own, then the spex of its tracks' numbers in track order, one per family (an
     * original and its revivals), as Spexify lets a revival's album have its original's numbers.
     */
    static List<SpexCatalog.Spex> albumSpex(final SpexCatalog.@Nullable Spex own, final List<SpexCatalog.Spex> ofTracks) {
        final Map<UUID, SpexCatalog.Spex> byFamily = new LinkedHashMap<>();

        if (own != null) {
            byFamily.put(family(own), own);
        }
        ofTracks.forEach(s -> byFamily.putIfAbsent(family(s), s));
        return List.copyOf(byFamily.values());
    }

    static int families(final List<SpexCatalog.Spex> spex) {
        return (int) spex.stream().map(WikiProposer::family).distinct().count();
    }

    private static UUID family(final SpexCatalog.Spex spex) {
        return spex.parentId() != null ? spex.parentId() : spex.id();
    }

    /**
     * Each record a catalogue number names: {@code CEP 001/002} is a double EP, the song register's {@code CEP 001} and
     * {@code CEP 002}; {@code CSCD 001-005} a box of five, {@code CSCD 001} to {@code CSCD 005}.
     */
    static List<String> catalogueNumbers(final String catalogue) {
        final Matcher range = Pattern.compile("^([A-ZÅÄÖ]+)\\s*(\\d+)\\s*-\\s*(\\d+)$").matcher(catalogue.strip());

        if (range.matches()) {
            final int from = Integer.parseInt(range.group(2));
            final int to = Integer.parseInt(range.group(3));

            if (from < to && to - from < 20) {
                return java.util.stream.IntStream.rangeClosed(from, to)
                        .mapToObj(n -> range.group(1) + " " + ("%0" + range.group(2).length() + "d").formatted(n)).toList();
            }
        }

        final Matcher m =Pattern.compile("^([A-ZÅÄÖ]+)\\s*(\\d+[a-z]?(?:\\s*/\\s*\\d+[a-z]?)+)$").matcher(catalogue.strip());

        if (!m.matches()) {
            return List.of(catalogue.strip());
        }
        return java.util.Arrays.stream(m.group(2).split("/")).map(n -> m.group(1) + " " + n.strip()).toList();
    }

    private void spexPage(final Proposal.Builder proposal, final Page page, final Template box, final Map<String, String> spexPaths,
                          final Map<String, String> targets) throws IOException {
        final String folder = spexFolder(box);
        final SpexMatch spex = catalog.folder(folder);
        final Group group = proposal.group(page.title(), match(spex.how(), spex.score(), spex.why()));
        final Map<String, Object> record = of("sourceKey", "wiki:" + page.title(), "spexId", spex.spex().map(s -> s.id().toString()).orElse(null));
        final List<Map<String, Object>> facts = new ArrayList<>();

        for (final Map.Entry<String, String> field : box.fields().entrySet()) {
            final String value = plain(field.getValue());
            final Optional<String> target = rules.wikiField("spex", field.getKey());

            if (value.isBlank() || target.isEmpty() || "ignore".equals(target.get())) {
                continue;
            }
            if ("premiere".equals(target.get())) {
                date(value).ifPresent(d -> record.put("premiere", d));

                final int at = value.indexOf(" i ");

                rules.wikiField("spex", "première.plats").filter(t -> at > 0)
                        .ifPresent(t -> place(record, facts, t, value.substring(at + 3).strip()));
            } else if ("performances".equals(target.get())) {
                final Performances performances = performances(value);

                if (performances.number() != null) {
                    record.put("performances", performances.number());
                }
                if (performances.note() != null) {
                    record.put("_note", performances.note());
                }
            } else if ("venues".equals(target.get())) {
                record.put("venues", List.of(value));
            } else if (target.get().startsWith("fact:")) {
                facts.add(of("kind", target.get().substring(5), "value", value));
            } else {
                put(record, target.get(), value);
            }
        }
        put(record, "facts", facts);
        if (record.size() > 2) {
            proposal.add(group, "pages", record);
        }
        spex.spex().ifPresent(s -> targets.put(page.title(), "path:/spex/" + s.id()));

        // Text beside the infobox becomes an article, linked from nothing but kept
        final List<Map<String, Object>> images = new ArrayList<>();
        final String body = markdown(proposal, page, spexPaths, images);

        if (body.length() > 200) {
            proposal.add(group, "articles", of("sourceKey", "wiki:" + page.title() + " (wiki)", "title", page.title() + " (från gamla wikin)",
                    "body", body, "categories", page.categories(), "images", images));
        }
    }

    private void recording(final Proposal.Builder proposal, final Page page, final Template box, final Map<String, Page> byTitle,
                           final Map<String, String> spexPaths, final Map<String, String> targets) throws IOException {
        final String name = plain(field(box, "skivnamn")).isBlank() ? page.title() : plain(field(box, "skivnamn"));
        // The page's title over the infobox when both name a catalogue number (George Washington - CEP 022, an EP, has
        // CLP 022 in its infobox, which is Christina's)
        final Matcher catalogue = CATALOGUE.matcher(CATALOGUE.matcher(page.title()).matches() ? page.title() : name);
        final Group group = new Group(page.title(), match(catalogue.matches() ? "exact" : "none", catalogue.matches() ? 1 : 0,
                catalogue.matches() ? "catalogue number from the title" : "no catalogue number in " + name), null, Map.of());
        final Map<String, Object> record = of("sourceKey", "wiki:" + page.title(),
                "catalogueNumber", catalogue.matches() ? catalogue.group(2).strip() : name,
                "title", plain(field(box, "dennaskiva")).isBlank() ? (catalogue.matches() ? catalogue.group(1) : name) : plain(field(box, "dennaskiva")));

        // The spex: the first link in the description to a spex page
        final Matcher link = LINK.matcher(field(box, "beskrivning"));

        while (link.find() && !record.containsKey("spexId")) {
            Page linked = byTitle.get(Text.key(link.group(1)));

            if (linked != null && Wikitext.redirect(linked.text()).isPresent()) {
                linked = byTitle.get(Text.key(Wikitext.redirect(linked.text()).get()));
            }

            final Optional<Template> spexBox = linked == null ? Optional.empty() : infobox(linked, "infobox spex");

            spexBox.flatMap(b -> catalog.folder(spexFolder(b)).spex()).ifPresent(s -> record.put("spexId", s.id().toString()));
        }
        // Else the title before the catalogue number and the year the description, release or recording names
        if (!record.containsKey("spexId") && catalogue.matches()) {
            year(plain(field(box, "beskrivning"))).or(() -> year(field(box, "inspelad"))).or(() -> year(field(box, "utgiven")))
                    .flatMap(y -> catalog.folder(y + " " + catalogue.group(1)).spex())
                    .ifPresent(s -> record.put("spexId", s.id().toString()));
        }
        for (final Map.Entry<String, String> field : box.fields().entrySet()) {
            final Optional<String> target = rules.wikiField("skiva", field.getKey());
            final String value = plain(field.getValue());

            if (value.isBlank() || target.isEmpty() || "ignore".equals(target.get())) {
                continue;
            }
            if ("front".equals(target.get()) || "back".equals(target.get())) {
                final Optional<WikiFile> file = wiki.file(field.getValue().strip());

                file.ifPresent(f -> record.put(target.get(), Objects.requireNonNull(discography).file(f.sha256(), "work:" + f.path(), field.getValue().strip())));
            } else if ("released".equals(target.get()) || "recorded".equals(target.get())) {
                put(record, target.get(), date(value).or(() -> year(value)).orElse(null));
            } else {
                put(record, target.get(), value);
            }
        }

        final List<Map<String, Object>> tracks = tracks(page.text());

        if (register != null) {
            // The infobox and the page title may disagree (CLP 022 and CEP 022): the register's record is either
            final Set<String> catalogues = new LinkedHashSet<>(catalogueNumbers((String) record.get("catalogueNumber")));
            final Matcher titled = CATALOGUE.matcher(page.title());

            if (titled.matches()) {
                catalogues.addAll(catalogueNumbers(titled.group(2)));
            }
            linkTracks(List.copyOf(catalogues), tracks);
        }
        put(record, "tracks", tracks);

        final List<Map<String, Object>> images = new ArrayList<>();
        final String rest = markdown(proposal, page, spexPaths, images).replaceAll("(?s)## Spårlista.*?(?=\\n## |\\z)", "").strip();

        if (rest.length() > 200) {
            put(record, "description", Optional.ofNullable((String) record.get("description")).map(d -> d + "\n\n").orElse("") + rest);
        }
        addRecord(group.key(), group.match(), record);
        // The record is Spexify's: its old address leads to its spex page, where the records are shown
        // A record of no spex (a compilation) has no page in Spexipedia for its old address
        targets.put(page.title(), record.get("spexId") != null ? "path:/spex/" + record.get("spexId") : SPEXIFY_ONLY);
    }

    private void article(final Proposal.Builder proposal, final Page page, final Map<String, String> spexPaths,
                         final Map<String, String> targets) throws IOException {
        final Group group = proposal.group(page.title(), match("exact", 1, "article"));
        final List<Map<String, Object>> images = new ArrayList<>();
        final String body = markdown(proposal, page, spexPaths, images);
        final int slash = page.title().lastIndexOf('/');

        proposal.add(group, "articles", of("sourceKey", "wiki:" + page.title(), "title", page.title(),
                "body", body.isBlank() ? "*(Tom sida i gamla wikin.)*" : body, "categories", page.categories(),
                "parentSourceKey", slash > 0 ? "wiki:" + page.title().substring(0, slash) : null, "images", images));
        targets.put(page.title(), "wiki:" + page.title());
    }

    /** Old titles to where they went; the wiki's own redirects follow their target. */
    private void redirects(final Proposal.Builder proposal, final List<Page> pages, final Map<String, String> targets) {
        final Group group = proposal.group("Omdirigeringar", match("exact", 1, "old titles"));
        final Map<String, String> byKey = new HashMap<>();
        final Map<String, String> redirectsTo = new HashMap<>();

        targets.forEach((title, target) -> byKey.putIfAbsent(Text.key(title), target));
        pages.forEach(p -> Wikitext.redirect(p.text()).ifPresent(r -> redirectsTo.put(Text.key(p.title()), r)));
        for (final Page page : pages) {
            if (page.ns() != 0) {
                continue;
            }

            String target = targets.get(page.title());
            final Optional<String> redirect = Wikitext.redirect(page.text());

            if (redirect.isPresent()) {
                // A redirect to a redirect (CCD 024 to Marie Curie - CCD 024 to Marie Curie - CCD 023) follows it
                String to = redirect.get();

                for (int hop = 0; hop < 5 && !byKey.containsKey(Text.key(to)) && redirectsTo.containsKey(Text.key(to)); hop++) {
                    to = redirectsTo.get(Text.key(to));
                }
                target = byKey.get(Text.key(to));
            }
            if (SPEXIFY_ONLY.equals(target)) {
                proposal.unplaced("wiki:" + page.title(), redirect.map(r -> "no redirect: leads to " + r + ", ").orElse("no redirect: ")
                        + "a record of no spex, which is an album of Spexify (spexify-wiki), and Spexipedia has no page for it");
                continue;
            }
            if (target == null) {
                proposal.unplaced("wiki:" + page.title(), redirect.map(r -> "redirects to " + r + ", which went nowhere").orElse("went nowhere"));
                continue;
            }
            proposal.add(group, "redirects", of("sourceKey", "wiki:redirect:" + page.title(), "oldTitle", page.title(),
                    "target", target.startsWith("path:") ? target.substring(5) : null,
                    "targetSourceKey", target.startsWith("wiki:") ? target : null));
        }
    }

    /**
     * Links the record's tracks to numbers through the song register's rows for the record: the row of the same
     * place on the record or the most similar title, then its number in the spex' music spreadsheet.
     */
    private void linkTracks(final List<String> catalogues, final List<Map<String, Object>> tracks) {
        final List<Entry> rows = new ArrayList<>();
        final List<List<Entry>> discs = new ArrayList<>();

        for (final String catalogue : catalogues) {
            final List<Entry> on = Objects.requireNonNull(register).onRecord(catalogue);

            discs.add(on);
            if (!on.isEmpty()) {
                rows.addAll(on);
                registerRecords.add(SongRegister.catalogueKey(catalogue));
            }
        }

        String side = null;
        int position = 0;

        for (int i = 0; i < tracks.size(); i++) {
            final Map<String, Object> track = tracks.get(i);
            final String title = String.valueOf(track.get("title"));
            final Matcher disc = DISC.matcher(String.valueOf(track.get("side")));

            // The place on its side or disc, as the register numbers the tracks of each record of a box
            position = Objects.equals(side, track.get("side")) ? position + 1 : 1;
            side = (String) track.get("side");

            // A box's disc N is the register's Nth record of its catalogue numbers
            final List<Entry> candidates = disc.matches() && Integer.parseInt(disc.group(1)) <= discs.size()
                    && !discs.get(Integer.parseInt(disc.group(1)) - 1).isEmpty() ? discs.get(Integer.parseInt(disc.group(1)) - 1) : rows;
            final int place = disc.matches() ? position : i + 1;
            Entry best = null;
            double bestScore = 0;

            for (final Entry row : candidates) {
                final double score = Text.similarity(row.title(), title) + (row.track() != null && row.track() == place ? 0.3 : 0);

                if (score > bestScore) {
                    bestScore = score;
                    best = row;
                }
            }
            if (best != null && bestScore >= 0.6) {
                linkNumber(track, best);
            }
            // Else the spex the wiki's track list names, and the number of that title in its music spreadsheet
            if (!track.containsKey("numberId") && track.get("spex") instanceof String spex) {
                linkNumber(track, new Entry("the wiki's track list", i, null, spex, null, title, "", "", null, null, false));
            }
            track.remove("spex");
        }
    }

    /** The register's records the wiki has no page for, with their tracks. */
    private void registerRecords() {
        for (final Map.Entry<String, List<Entry>> record : Objects.requireNonNull(register).records().entrySet()) {
            if (registerRecords.contains(SongRegister.catalogueKey(record.getKey()))) {
                continue;
            }

            final List<Entry> rows = record.getValue().stream()
                    .sorted(java.util.Comparator.comparing((Entry e) -> e.track() == null ? Integer.MAX_VALUE : e.track())).toList();
            final String catalogue = record.getKey().toUpperCase(Locale.ROOT).replaceFirst("^([A-ZÅÄÖ]+)[-\\s]*", "$1 ");
            final String title = rows.stream().map(Entry::recordTitle).filter(t -> !t.isBlank()).findFirst().orElse(catalogue);
            final Map<String, Object> recording = of("sourceKey", "register:" + SongRegister.catalogueKey(record.getKey()),
                    "catalogueNumber", catalogue, "title", title);
            final Set<String> folders = new LinkedHashSet<>();
            final List<Map<String, Object>> tracks = new ArrayList<>();

            for (final Entry row : rows) {
                final Map<String, Object> track = of("title", row.title());

                linkNumber(track, row).ifPresent(folders::add);
                tracks.add(track);
            }
            if (folders.size() == 1) {
                catalog.folder(folders.iterator().next()).spex().ifPresent(s -> recording.put("spexId", s.id().toString()));
            }
            recording.put("_source", "song register, " + rows.getFirst().sheet());
            put(recording, "tracks", tracks);
            addRecord("Låtregistret: " + catalogue, match("exact", 1, "a record of the song register the wiki has no page for"), recording);
        }
    }

    /**
     * The spex books (Chalmersspex I, II …) as books of Spexarkivet (its spec, 4.7): documents of the kind Spexbok, their
     * songs the spex' numbers in the order of the spex; a song the book has only the words of is marked text only. A
     * scan of the book, which the archive's own proposal brings as a document of its own, is merged into it by an editor.
     */
    private void spexBooks() {
        final Proposal.Builder proposal = Objects.requireNonNull(books);
        final Map<Integer, List<Entry>> books = new java.util.TreeMap<>();

        Objects.requireNonNull(register).entries().stream().filter(e -> e.book() != null)
                .forEach(e -> books.computeIfAbsent(e.book(), b -> new ArrayList<>()).add(e));
        for (final Map.Entry<Integer, List<Entry>> book : books.entrySet()) {
            final String roman = roman(book.getKey());
            final Group group = proposal.group("Spexbok " + roman, match("exact", 1, "a spex book of the song register"));
            final List<Map<String, Object>> songs = new ArrayList<>();

            book.getValue().stream()
                    .sorted(java.util.Comparator.comparing((Entry e) -> e.year() == null ? 0 : e.year())
                            .thenComparing(e -> e.position() == null ? 0 : e.position()))
                    .forEach(row -> {
                        final Map<String, Object> song = of("title", row.title(), "textOnly", row.textOnly());

                        linkNumber(song, row);
                        songs.add(song);
                    });
            proposal.add(group, "documents", of("sourceKey", "register:spexbok:" + book.getKey(), "title", "Chalmersspex " + roman, "kind", "Spexbok",
                    "volume", book.getKey(), "songs", songs,
                    "_note", "From the song register; merge it with the scan of the book from the archive, if there is one"));
        }
    }

    /** Puts the number the row names on the track, as a reference to Spexipedia's proposal; the spex folder if found. */
    private Optional<String> linkNumber(final Map<String, Object> track, final Entry row) {
        return Objects.requireNonNull(register).link(row).map(linked -> {
            track.put("numberId", SpexData.numberRef(linked.spexFolder(), linked.number()));
            track.put("_number", linked.spexFolder() + " · " + linked.number().title() + " (" + row.source() + ", " + linked.match().how() + ")");
            track.put("_spexFolder", linked.spexFolder());
            return linked.spexFolder();
        });
    }

    static String roman(final int n) {
        final int[] values = {10, 9, 5, 4, 1};
        final String[] letters = {"X", "IX", "V", "IV", "I"};
        final StringBuilder out = new StringBuilder();
        int left = n;

        for (int i = 0; i < values.length; i++) {
            while (left >= values[i]) {
                out.append(letters[i]);
                left -= values[i];
            }
        }
        return out.toString();
    }

    /** The tracks of the Spårlista table: rows {@code Sid 1} start a side, then a number and a title per row. */
    static List<Map<String, Object>> tracks(final String text) {
        final List<Map<String, Object>> tracks = new ArrayList<>();
        final int heading = text.indexOf("Spårlista");
        final int start = heading < 0 ? -1 : text.indexOf("{|", heading);
        final int end = start < 0 ? -1 : text.indexOf("\n|}", start);

        if (end < 0) {
            return tracks;
        }

        String side = null;
        int spexColumn = -1;

        for (final List<String> row : Wikitext.rows(text.substring(start, end))) {
            final List<String> cells = row.stream().map(c -> plain(c).strip()).filter(c -> !c.isEmpty()).toList();

            if (cells.isEmpty()) {
                continue;
            }

            final Matcher sideRow = SIDE.matcher(cells.getFirst());

            if (cells.size() > 1 && cells.stream().skip(1).anyMatch(c -> c.matches(HEADING))) {
                // A heading row: "cd1 | Låt | Spex" starts a disc of a box, and may have a column of the track's spex
                final Matcher disc = DISC.matcher(cells.getFirst());

                if (disc.matches()) {
                    side = "cd" + Integer.parseInt(disc.group(1));
                } else if (sideRow.matches()) {
                    side = sideRow.group(1) != null ? sideRow.group(1) : sideRow.group(2);
                }
                spexColumn = -1;
                for (int c = 1; c < cells.size(); c++) {
                    if (cells.get(c).equalsIgnoreCase("spex")) {
                        spexColumn = c;
                    }
                }
            } else if (cells.size() == 1 && DISC.matcher(cells.getFirst()).matches()) {
                side = "cd" + Integer.parseInt(DISC.matcher(cells.getFirst()).replaceFirst("$1"));
            } else if (sideRow.matches() && cells.size() == 1) {
                side = sideRow.group(1) != null ? sideRow.group(1) : sideRow.group(2);
            } else {
                final boolean numbered = cells.size() > 1 && cells.getFirst().matches("[A-Za-z]?\\d+[.:]?");
                final String title = numbered ? cells.get(1) : cells.getFirst();

                if (!title.matches(HEADING)) {
                    final Map<String, Object> track = of("side", side, "title", title);

                    if (numbered && spexColumn > 0 && spexColumn < cells.size()) {
                        put(track, "spex", cells.get(spexColumn));
                    }
                    tracks.add(track);
                }
            }
        }
        return tracks;
    }

    private String markdown(final Proposal.Builder proposal, final Page page, final Map<String, String> spexPaths,
                            final List<Map<String, Object>> images) {
        final String body = Wikitext.toMarkdown(page.text(), name -> {
            try {
                final Optional<WikiFile> file = wiki.file(name);

                if (file.isEmpty()) {
                    log.warn("The wiki has no file {} (on {})", name, page.title());
                    return Optional.empty();
                }

                final String key = file.get().sha256().substring(0, 16);

                if (images.stream().noneMatch(i -> key.equals(i.get("key")))) {
                    images.add(of("key", key, "file", proposal.file(file.get().sha256(), "work:" + file.get().path(), name)));
                }
                return Optional.of(key);
            } catch (final IOException | RuntimeException e) {
                log.warn("Could not download {}: {}", name, e.getMessage());
                return Optional.empty();
            }
        });

        // Links to spex pages go to the spex; other links stay wiki links to articles
        return LINK.matcher(body).replaceAll(m -> {
            final String path = spexPaths.get(Text.key(m.group(1)));

            return Matcher.quoteReplacement(path == null ? m.group() : "[" + (m.group(2) != null ? m.group(2) : m.group(1)) + "](" + path + ")");
        });
    }

    /** "2013 Zheng" from an infobox's spexår (the first year of "2013/2014") and uppsättning. */
    private static String spexFolder(final Template box) {
        return year(field(box, "spexår")).orElse("") + " " + plain(field(box, "uppsättning"));
    }

    private static Optional<Template> infobox(final Page page, final String name) {
        return Wikitext.templates(page.text()).stream().filter(t -> t.name().toLowerCase(Locale.ROOT).equals(name)).findFirst();
    }

    private static String field(final Template template, final String name) {
        return template.fields().getOrDefault(name, "");
    }

    /** Wikitext as plain text: links as their labels, no markup. */
    static String plain(final String wikitext) {
        return LINK.matcher(wikitext).replaceAll(m -> Matcher.quoteReplacement(m.group(2) != null ? m.group(2) : m.group(1)))
                .replaceAll("(?i)<br\\s*/?>", ", ").replaceAll("<[^>]+>", "").replace("'''", "").replace("''", "").strip();
    }

    /** A value the rules send to a fact, or to the page's venues. */
    private static void place(final Map<String, Object> record, final List<Map<String, Object>> facts, final String target, final String value) {
        if ("venues".equals(target)) {
            record.put("venues", List.of(value));
        } else if (target.startsWith("fact:")) {
            facts.add(of("kind", target.substring(5), "value", value));
        }
    }

    /**
     * The number of performances, and a note for a person when the wiki said more than a number ("31 st + 1nyupps",
     * "34st(?)") or no number at all ("? st"): the first number is taken.
     */
    record Performances(@Nullable Integer number, @Nullable String note) {
    }

    static Performances performances(final String text) {
        final String value = text.strip();

        if (PERFORMANCES.matcher(value).matches()) {
            return new Performances(Integer.valueOf(FIRST_NUMBER.matcher(value).results().findFirst().orElseThrow().group()), null);
        }

        final Matcher first = FIRST_NUMBER.matcher(value);
        final String note = "the old wiki says \"" + value + "\" performances; check the number";

        return first.find() ? new Performances(Integer.valueOf(first.group()), note) : new Performances(null, note);
    }

    /** yyyy-mm-dd from {@code 15 april 1967}, {@code 13/10 1967} or {@code 1967-04-15}. */
    static Optional<String> date(final String text) {
        Matcher m = DATE_NAMED.matcher(text);

        if (m.find()) {
            return Optional.of("%s-%02d-%02d".formatted(m.group(3), MONTHS.indexOf(m.group(2).toLowerCase(Locale.ROOT)) + 1, Integer.parseInt(m.group(1))));
        }
        m = DATE_SLASH.matcher(text);
        if (m.find() && Integer.parseInt(m.group(2)) <= 12) {
            return Optional.of("%s-%02d-%02d".formatted(m.group(3), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1))));
        }
        m = DATE_ISO.matcher(text);
        return m.find() ? Optional.of(m.group()) : Optional.empty();
    }

    static Optional<String> year(final String text) {
        final Matcher m = YEAR.matcher(text);

        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }

}
