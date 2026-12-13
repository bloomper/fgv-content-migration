package nu.fgv.migration;

import nu.fgv.migration.propose.Proposal;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ReportTest {

    @Test
    void groupsReasonsByTheirCountsButKeepsYearsAndCatalogueNumbers() {
        assertThat(Report.reasonGroup("not migrated: a folder of kind Övrigt with only 2 photos and videos is too small"))
                .isEqualTo("not migrated: a folder of kind Övrigt with only N photos and videos is too small");
        assertThat(Report.reasonGroup("its folder mixes 9 numbered and 31 unnumbered recordings"))
                .isEqualTo("its folder mixes N numbered and N unnumbered recordings");
        assertThat(Report.reasonGroup("matches no number of 2012 Bröderna Lumière")).isEqualTo("matches no number of 2012 Bröderna Lumière");
        assertThat(Report.reasonGroup("redirects to Chalmersspexets samlings-LP I - SCLP 01, which went nowhere"))
                .isEqualTo("redirects to Chalmersspexets samlings-LP I - SCLP 01, which went nowhere");
        assertThat(Report.reasonGroup("redirects to Jubelspår - CSCD 006-007")).isEqualTo("redirects to Jubelspår - CSCD 006-007");
    }

    @Test
    void groupsFailuresWithoutTheFileTheyName() {
        assertThat(Report.failureGroup("Filtypen tillåts inte i arkivet: KonjAcapella.mid (application/x-sibelius)."))
                .isEqualTo("Filtypen tillåts inte i arkivet (application/x-sibelius)");
        assertThat(Report.failureGroup("Filtypen tillåts inte i arkivet: ~$kgrund.docx (application/x-ms-owner)."))
                .isEqualTo("Filtypen tillåts inte i arkivet (application/x-ms-owner)");
        assertThat(Report.failureGroup("Fältet parentSourceKey är inte giltigt.")).isEqualTo("Fältet parentSourceKey är inte giltigt.");
    }

    @Test
    void listsTheFilesOfEachRecordByItsSourceKey() {
        final Proposal.Builder builder = Proposal.builder("archive", "archive", "documents", "documentVersions");
        final Proposal.Group group = builder.group("2011 Marie Curie", Map.of("how", "exact"));

        builder.add(group, "documents", Map.of("sourceKey", "archive:doc", "title", "Arrangemang"));
        builder.add(group, "documentVersions", Map.of("sourceKey", "archive:doc/v1", "files", List.of(
                Map.of("file", builder.file("aaa", "2011 Marie Curie/15/KonjAcapella.mid", "KonjAcapella.mid"), "title", "mid"),
                Map.of("file", builder.file("bbb", "2011 Marie Curie/15/KonjAcapella.pdf", "KonjAcapella.pdf"), "title", "pdf"))));
        builder.add(group, "documentVersions", Map.of("sourceKey", "archive:doc/v2",
                "poster", builder.file("aaa", "elsewhere/KonjAcapella.mid", "KonjAcapella.mid")));

        assertThat(Report.recordFiles(builder.build())).containsOnly(
                Map.entry("archive:doc/v1", List.of("2011 Marie Curie/15/KonjAcapella.mid", "2011 Marie Curie/15/KonjAcapella.pdf")),
                Map.entry("archive:doc/v2", List.of("2011 Marie Curie/15/KonjAcapella.mid")));
    }
}
