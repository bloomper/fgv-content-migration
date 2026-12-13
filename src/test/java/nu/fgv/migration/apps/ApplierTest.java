package nu.fgv.migration.apps;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ApplierTest {

    @Test
    void aDryRunKnowsWhatItCreatedInAnEarlierBatch() {
        final Map<String, Object> version = Map.of("sourceKey", "archive:a/b.pdf", "parentSourceKey", "archive:a#unmatched", "label", "b");

        assertThat(Applier.createdEarlier(version, Set.of("archive:a#unmatched"))).contains("archive:a#unmatched");
        assertThat(Applier.createdEarlier(version, Set.of("archive:other"))).isEmpty();
        assertThat(Applier.createdEarlier(null, Set.of("archive:a#unmatched"))).isEmpty();
        assertThat(Applier.createdEarlier(Map.of("_noteSourceKey", "archive:a#unmatched"), Set.of("archive:a#unmatched"))).isEmpty();
    }
}
