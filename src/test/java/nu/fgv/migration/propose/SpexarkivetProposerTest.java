package nu.fgv.migration.propose;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SpexarkivetProposerTest {

    private static Map<String, Object> document(final String spex, final String title, final String folder) {
        return new HashMap<>(Map.of("spexId", spex, "title", title, "_folder", folder));
    }

    @Test
    void documentsOfFoldersWithTheSameNameGetTheFolderAboveToo() {
        final String orchestra = "Arrangemang – Kristian Tyrann – Orkester";
        final List<Map<String, Object>> documents = List.of(
                document("1", orchestra, "2010 Kristian Tyrann/Musik/Arrangemang/Övrigt/5. Låt/Orkester"),
                document("1", orchestra, "2010 Kristian Tyrann/Musik/Arrangemang/Övrigt/7. Låt/Orkester"),
                document("1", "Arrangemang – Kristian Tyrann – Midi", "2010 Kristian Tyrann/Musik/Arrangemang/Övrigt/Midi"),
                document("2", orchestra, "2011 Annan/Musik/Arrangemang/Övrigt/Orkester"));

        SpexarkivetProposer.uniqueTitles(documents);

        assertThat(documents).extracting(d -> d.get("title")).containsExactly(
                "Arrangemang – Kristian Tyrann – 5. Låt / Orkester", "Arrangemang – Kristian Tyrann – 7. Låt / Orkester",
                "Arrangemang – Kristian Tyrann – Midi", "Arrangemang – Kristian Tyrann – Orkester");
        assertThat(documents).noneMatch(d -> d.containsKey("_folder"));
    }

    @Test
    void twoFoldersThatStillCollideAreNumbered() {
        final List<Map<String, Object>> documents = List.of(
                document("1", "Arrangemang – A – Midi", "x/Midi"), document("1", "Arrangemang – A – Midi", "y/Midi"),
                document("1", "Arrangemang – A – Midi", "y/Midi"));

        SpexarkivetProposer.uniqueTitles(documents);

        assertThat(documents).extracting(d -> d.get("title")).containsExactly("Arrangemang – A – x / Midi", "Arrangemang – A – y / Midi",
                "Arrangemang – A – y / Midi (2)");
    }
}
