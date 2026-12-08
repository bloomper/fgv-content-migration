package nu.fgv.migration.propose;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MediaProposersTest {

    private static Map<String, Object> video(final String spex, final String title, final String kind) {
        return new HashMap<>(Map.of("spexIds", List.of(spex), "title", title, "kind", kind));
    }

    @Test
    void twoVideosOfOneSpexWithOneTitleGetTheirKindAndANumber() {
        final List<Map<String, Object>> records = List.of(
                video("1", "Arthur 2005", "Föreställning"), video("1", "Arthur 2005", "Buskföreställning"),
                video("2", "Arthur 2005", "Föreställning"),
                video("3", "Film", "Övrigt"), video("3", "Film", "Övrigt"));

        MediaProposers.uniqueTitles(records);

        assertThat(records).extracting(r -> r.get("title")).containsExactly("Arthur 2005 (Föreställning)", "Arthur 2005 (Buskföreställning)",
                "Arthur 2005", "Film (Övrigt)", "Film (Övrigt) 2");
    }
}
