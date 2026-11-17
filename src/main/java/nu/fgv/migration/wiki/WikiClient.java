package nu.fgv.migration.wiki;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.archive.Inventory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The old MediaWiki (1.31) through its public API: every page of the main and category namespaces with its text and
 * categories, and the files the pages show. Kept in {@code wiki/} in the work folder, so proposing again needs no
 * network; delete the folder to read the wiki again.
 */
@Component
public class WikiClient {

    private static final Logger log = LoggerFactory.getLogger(WikiClient.class);

    /** A page: namespace 0 (articles) or 14 (categories). */
    public record Page(int ns, String title, String text, List<String> categories) {
    }

    /** A downloaded file: its SHA-256 and where it is, relative to the work folder. */
    public record WikiFile(String sha256, String path) {
    }

    private final MigrationProperties properties;
    private final JsonMapper jsonMapper;
    private final RestClient rest = RestClient.builder().defaultHeader("User-Agent", "fgv-content-migration/1.0").build();

    public WikiClient(final MigrationProperties properties, final JsonMapper jsonMapper) {
        this.properties = properties;
        this.jsonMapper = jsonMapper;
    }

    public List<Page> pages() throws IOException {
        final Path cache = properties.work("wiki", "pages.json");

        if (Files.exists(cache)) {
            return jsonMapper.readValue(cache.toFile(), new TypeReference<List<Page>>() {
            });
        }

        final Map<Long, Page> pages = new TreeMap<>();

        for (final int ns : new int[]{0, 14}) {
            Map<String, String> next = Map.of();

            do {
                final Map<String, String> params = new LinkedHashMap<>(Map.of("action", "query", "format", "json", "formatversion", "2",
                        "generator", "allpages", "gapnamespace", String.valueOf(ns), "gaplimit", "50",
                        "prop", "revisions|categories", "rvprop", "content", "cllimit", "max"));

                params.putAll(next);

                final JsonNode response = get(params);

                for (final JsonNode node : response.path("query").path("pages")) {
                    final long id = node.path("pageid").asLong();
                    final Page known = pages.get(id);
                    final List<String> categories = new ArrayList<>(known == null ? List.of() : known.categories());

                    node.path("categories").forEach(c -> categories.add(c.path("title").asString().replaceFirst("^[^:]+:", "")));

                    final String text = node.path("revisions").path(0).path("content").asString(known == null ? "" : known.text());

                    pages.put(id, new Page(ns, node.path("title").asString(), text.isEmpty() && known != null ? known.text() : text, categories));
                }
                next = new LinkedHashMap<>();
                for (final Map.Entry<String, JsonNode> entry : response.path("continue").properties()) {
                    next.put(entry.getKey(), entry.getValue().asString());
                }
            } while (!next.isEmpty());
        }
        Files.createDirectories(cache.getParent());
        jsonMapper.writeValue(cache.toFile(), new ArrayList<>(pages.values()));
        log.info("Read {} pages from the wiki", pages.size());
        return new ArrayList<>(pages.values());
    }

    /** Downloads a file the wiki shows, once. */
    public Optional<WikiFile> file(final String name) throws IOException {
        final String title = name.replace('_', ' ').strip();
        final String safe = title.replaceAll("[^\\p{L}\\p{N}._ -]", "_");
        final Path target = properties.work("wiki", "files", safe);

        if (!Files.exists(target)) {
            final JsonNode info = get(Map.of("action", "query", "format", "json", "formatversion", "2", "titles", "Fil:" + title,
                    "prop", "imageinfo", "iiprop", "url"));
            final String url = info.path("query").path("pages").path(0).path("imageinfo").path(0).path("url").asString("");

            if (url.isEmpty()) {
                return Optional.empty();
            }
            Files.createDirectories(target.getParent());

            final Path temp = target.resolveSibling(safe + ".part");

            try (InputStream in = URI.create(url).toURL().openStream()) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return Optional.of(new WikiFile(Inventory.sha256(target), "wiki/files/" + safe));
    }

    private JsonNode get(final Map<String, String> params) {
        final StringBuilder query = new StringBuilder();

        params.forEach((key, value) -> query.append(query.isEmpty() ? "?" : "&").append(key).append('=')
                .append(java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8)));

        // MediaWiki 1.31 refuses an address ending in a file extension such as .jpg (an old guard for Internet Explorer)
        final URI uri = URI.create(properties.wikiApiUrl() + query + "&*");
        final JsonNode response;

        try {
            response = rest.get().uri(uri).retrieve().body(JsonNode.class);
        } catch (final org.springframework.web.client.RestClientException e) {
            throw new IllegalStateException("The wiki gave no answer to " + uri + ": " + e.getMessage(), e);
        }

        if (response == null || response.has("error")) {
            throw new IllegalStateException("The wiki answered " + response);
        }
        return response;
    }
}
