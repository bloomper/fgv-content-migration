package nu.fgv.migration.wiki;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Rules;
import nu.fgv.migration.apps.Applier;
import nu.fgv.migration.apps.Apps;
import nu.fgv.migration.apps.SpexCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Proposes from the real old wiki, with spex made up from a list of archive folders, to look at the result by hand:
 * {@code WIKI_LIVE_WORK=<folder> SPEX_FOLDERS=<file> ./gradlew test --tests '*WikiLiveTest'}.
 */
@EnabledIfEnvironmentVariable(named = "WIKI_LIVE_WORK", matches = ".+")
class WikiLiveTest {

    @Test
    void proposesFromTheWiki() throws Exception {
        final Path work = Path.of(System.getenv("WIKI_LIVE_WORK"));
        final MigrationProperties properties = new MigrationProperties(Path.of("/archive"), work, "", "", "", Map.of(),
                "https://spexipedia.fgv.nu/api.php", 0.82, 200);
        final JsonMapper json = JsonMapper.builder().build();
        final List<Map<String, Object>> spex = Files.readAllLines(Path.of(System.getenv("SPEX_FOLDERS"))).stream()
                .map(folder -> Map.<String, Object>of("id", UUID.nameUUIDFromBytes(folder.getBytes()).toString(), "year", folder.substring(0, 4),
                        "title", folder.substring(5), "revival", false))
                .toList();
        final Apps apps = new Apps(properties, json) {
            @Override
            public JsonNode graphql(final String app, final String query, final Map<String, Object> variables) {
                return json.valueToTree(Map.of("spexAll", spex));
            }
        };
        final Rules rules = new Rules(properties);
        final WikiProposer proposer = new WikiProposer(new WikiClient(properties, json), new SpexCatalog(apps, rules, properties), rules);

        new Applier(properties, apps, json).save(proposer.propose());
    }
}
