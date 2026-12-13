package nu.fgv.migration.wiki;

import nu.fgv.migration.apps.SpexCatalog.Spex;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class WikiRecordsTest {

    private static final Spex KATARINA = new Spex(UUID.randomUUID(), "1959", "Katarina II", false, null);
    private static final Spex BOJAN = new Spex(UUID.randomUUID(), "1948", "Bojan", false, null);
    private static final Spex SNORRE = new Spex(UUID.randomUUID(), "1995", "Snorre", false, null);
    private static final Spex SNORRE_2022 = new Spex(UUID.randomUUID(), "2022", null, true, SNORRE.id());

    @Test
    void aCompilationIsAboutTheSpexOfItsNumbers() {
        final List<Spex> spex = WikiProposer.albumSpex(null, List.of(KATARINA, BOJAN, KATARINA));

        assertThat(spex).containsExactly(KATARINA, BOJAN);
        assertThat(WikiProposer.families(spex)).isEqualTo(2);
    }

    @Test
    void anAlbumKeepsItsOwnSpexFirst() {
        assertThat(WikiProposer.albumSpex(BOJAN, List.of(KATARINA))).containsExactly(BOJAN, KATARINA);
    }

    @Test
    void aRevivalsAlbumWithItsOriginalsNumbersIsNoCompilation() {
        final List<Spex> spex = WikiProposer.albumSpex(SNORRE_2022, List.of(SNORRE, SNORRE));

        assertThat(spex).containsExactly(SNORRE_2022);
        assertThat(WikiProposer.families(spex)).isEqualTo(1);
    }

    @Test
    void aDoubleRecordIsBothOfTheRegistersRecords() {
        assertThat(WikiProposer.catalogueNumbers("CEP 001/002")).containsExactly("CEP 001", "CEP 002");
        assertThat(WikiProposer.catalogueNumbers("CEP 009 / 010")).containsExactly("CEP 009", "CEP 010");
        assertThat(WikiProposer.catalogueNumbers("CCD 026v")).containsExactly("CCD 026v");
        assertThat(WikiProposer.catalogueNumbers("Pärlor och flugor")).containsExactly("Pärlor och flugor");
    }

    @Test
    void aBoxIsEachOfItsRecords() {
        assertThat(WikiProposer.catalogueNumbers("CSCD 001-005")).containsExactly("CSCD 001", "CSCD 002", "CSCD 003", "CSCD 004", "CSCD 005");
        assertThat(WikiProposer.catalogueNumbers("CSCD 006-007")).containsExactly("CSCD 006", "CSCD 007");
    }

    @Test
    void aBoxsDiscHeadingsAreNoTracks() {
        final String box = """
                == Spårlista ==
                {| class="toccolours"
                |-
                | '''cd1'''
                | '''Låt'''
                | '''Spex'''
                |-
                ! bgcolor="#E7EBEE" | 1
                | Friarduett
                | Bojan
                |-
                | '''cd2'''
                | '''Låt'''
                | '''Spex'''
                |-
                ! bgcolor="#E7EBEE" | 1
                | Mamma Marys sång
                | Erik 14
                |}
                """;

        assertThat(WikiProposer.tracks(box)).containsExactly(
                Map.of("side", "cd1", "title", "Friarduett", "spex", "Bojan"),
                Map.of("side", "cd2", "title", "Mamma Marys sång", "spex", "Erik 14"));
    }

    @Test
    void aSideInAHeadingRowIsTheSide() {
        final String record = """
                == Spårlista ==
                {| class="toccolours"
                |-
                | '''sid 1'''
                | '''Låt'''
                | '''Spex'''
                |-
                ! bgcolor="#E7EBEE" | 1
                | Landstigningsvisa
                | Bojan
                |}
                """;

        assertThat(WikiProposer.tracks(record)).containsExactly(Map.of("side", "1", "title", "Landstigningsvisa", "spex", "Bojan"));
    }
}
