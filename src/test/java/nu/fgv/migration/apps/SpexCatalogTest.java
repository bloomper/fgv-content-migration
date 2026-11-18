package nu.fgv.migration.apps;

import nu.fgv.migration.MigrationProperties;
import nu.fgv.migration.Rules;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Matching folders and files to Spexipedia's spex, which the migration never creates.
 */
class SpexCatalogTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SPEX = """
            {"spexAll": [
              {"id": "00000000-0000-0000-0000-000000001950", "year": "1950", "title": "Cæsarion", "revival": false, "parent": null},
              {"id": "00000000-0000-0000-0000-000000001953", "year": "1953", "title": "Cæsarion", "revival": false, "parent": null},
              {"id": "00000000-0000-0000-0000-000000001978", "year": "1978", "title": "Cæsarion", "revival": true, "parent": {"id": "00000000-0000-0000-0000-000000001950"}},
              {"id": "00000000-0000-0000-0000-000000002010", "year": "2010", "title": "Cæsarion", "revival": true, "parent": {"id": "00000000-0000-0000-0000-000000001950"}},
              {"id": "00000000-0000-0000-0000-000000002008", "year": "2008", "title": "Cæsarion", "revival": true, "parent": {"id": "00000000-0000-0000-0000-000000001953"}},
              {"id": "00000000-0000-0000-0000-000000001979", "year": "1979", "title": "Knappt ett Chalmersspex", "revival": false, "parent": null}
            ]}""";

    private final SpexCatalog catalog;

    SpexCatalogTest() {
        final MigrationProperties properties = new MigrationProperties(Path.of("/archive"), Path.of("work"), "", "", "", Map.of(), "", 0.82, 200);
        final Apps apps = new Apps(properties, JSON) {
            @Override
            public JsonNode graphql(final String app, final String query, final Map<String, Object> variables) {
                return JSON.readTree(SPEX);
            }
        };

        catalog = new SpexCatalog(apps, new Rules(properties), properties);
    }

    @Test
    void aRevivalIsFoundAmongTheFoldersSpexFirst() {
        assertThat(catalog.revival("1950 Cæsarion", "1950 Cæsarion/Videoinspelning/Nyuppsättning/1950_Caesarion_nyuppsattning_2010.mp4")
                .spex()).hasValueSatisfying(spex -> assertThat(spex.year()).isEqualTo("2010"));
    }

    @Test
    void aRevivalFiledWithAnotherSpexOfTheSameTitleIsFound() {
        assertThat(catalog.revival("1950 Cæsarion", "1950 Cæsarion/Videoinspelning/Nyuppsättning/1950_Caesarion_nyuppsattning_2008.mp4"))
                .satisfies(match -> assertThat(match.spex()).hasValueSatisfying(spex -> assertThat(spex.parentId().toString()).endsWith("1953")))
                .satisfies(match -> assertThat(match.how()).isEqualTo("fuzzy"));
    }

    @Test
    void aFolderSpelledOtherwiseIsMatchedThroughTheTitleTable() {
        assertThat(catalog.folder("1979 Knappen").spex()).hasValueSatisfying(spex -> assertThat(spex.title()).isEqualTo("Knappt ett Chalmersspex"));
    }
}
