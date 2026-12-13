package nu.fgv.migration.wiki;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class WikitextTest {

    private static final String RECORD = """
            {{Infobox skiva
            | skivnamn	=Alexander - CEP 019
            | skivkonvolut	=Cep-019.jpg
            | beskrivning	=Spexskiva med låtar från<br>[[Alexander]]<br>Chalmerspexet 1967
            | media	 	=EP
            | utgiven	=13/10 1967
            | nästaskiva	=[[Richard III - CEP 020|Richard III]]
            }}


            == Spårlista ==

            {| class="toccolours"  border=1 cellpadding=2 cellspacing=0 style="float: width: 265px;"
            |-
            | '''Sid 1'''
            |\s
            |-
            ! bgcolor="#E7EBEE" | 1
            | Alexanders stödförband
            |-
            ! bgcolor="#E7EBEE" | 2
            | Spionkvartett
            |-
            | '''Sid 2'''
            |\s
            |-
            ! bgcolor="#E7EBEE" | 1
            | Missnöjestrio
            |}
            [[Kategori:EP]]
            """;

    @Test
    void readsInfoboxFields() {
        final Wikitext.Template box = Wikitext.templates(RECORD).getFirst();

        assertThat(box.name()).isEqualTo("Infobox skiva");
        assertThat(box.fields()).containsEntry("skivnamn", "Alexander - CEP 019").containsEntry("utgiven", "13/10 1967")
                .containsEntry("nästaskiva", "[[Richard III - CEP 020|Richard III]]");
    }

    @Test
    void readsTheTrackListBySide() {
        assertThat(WikiProposer.tracks(RECORD)).containsExactly(
                Map.of("side", "1", "title", "Alexanders stödförband"),
                Map.of("side", "1", "title", "Spionkvartett"),
                Map.of("side", "2", "title", "Missnöjestrio"));
    }

    @Test
    void parsesSwedishDates() {
        assertThat(WikiProposer.date("15 april 1967 i [[Stenhammarsalen]]")).contains("1967-04-15");
        assertThat(WikiProposer.date("13/10 1967")).contains("1967-10-13");
        assertThat(WikiProposer.date("våren 1967")).isEmpty();
        assertThat(WikiProposer.year("våren 1967")).contains("1967");
    }

    @Test
    void takesTheFirstNumberOfPerformancesAndNotesWhatElseTheWikiSays() {
        assertThat(WikiProposer.performances("33 st")).isEqualTo(new WikiProposer.Performances(33, null));
        assertThat(WikiProposer.performances("1st")).isEqualTo(new WikiProposer.Performances(1, null));
        assertThat(WikiProposer.performances("7")).isEqualTo(new WikiProposer.Performances(7, null));
        assertThat(WikiProposer.performances("12st +1nyupps").number()).isEqualTo(12);
        assertThat(WikiProposer.performances("12st +1nyupps").note()).contains("12st +1nyupps");
        assertThat(WikiProposer.performances("34st(?)").number()).isEqualTo(34);
        assertThat(WikiProposer.performances("? st")).isEqualTo(new WikiProposer.Performances(null,
                "the old wiki says \"? st\" performances; check the number"));
    }

    @Test
    void convertsMarkupToMarkdown() {
        final String text = """
                [[Bild:Adriancuppokal.jpg|thumb|Pokalen]]
                Det '''prestigeladdade''' mötet i ''fotboll'' mellan CS och [[Spexet|spexet]].<br>Se [http://sv.wikipedia.org/wiki/X Valerius Hansson].
                == Resultat ==
                * Första
                ** Andra
                # Ett
                {| class="wikitable"
                ! År !! Segrare
                |-
                | 1978 || [[Spexet|Spexet]]
                |}
                __NOTOC__
                [[Kategori:Spexikon]]
                """;

        final String markdown = Wikitext.toMarkdown(text, name -> "Adriancuppokal.jpg".equals(name) ? Optional.of("abc") : Optional.empty());

        assertThat(markdown).startsWith("![Pokalen](import:abc)")
                .contains("Det **prestigeladdade** mötet i *fotboll* mellan CS och [[Spexet|spexet]].\\\nSe [Valerius Hansson](http://sv.wikipedia.org/wiki/X).")
                .contains("## Resultat")
                .contains("- Första\n  - Andra\n1. Ett")
                .contains("| År | Segrare |\n| --- | --- |\n| 1978 | [[Spexet]] |")
                .doesNotContain("Kategori").doesNotContain("NOTOC");
    }

    @Test
    void recognisesRedirects() {
        assertThat(Wikitext.redirect("#OMDIRIGERING [[Adrian Cup]]")).contains("Adrian Cup");
        assertThat(Wikitext.redirect("#REDIRECT [[A#b]]")).contains("A");
        assertThat(Wikitext.redirect("Text")).isEmpty();
        assertThat(Wikitext.rows("{|\n| a || b\n|}")).isEqualTo(List.of(List.of("a", "b")));
    }

    @Test
    void breaksBecomeBackslashesOnlyWhereMarkdownBreaksTheLine() {
        assertThat(Wikitext.lineBreaks("Namn: Ali<br>\nÅlder: 48<br>\n\nNästa")).isEqualTo("Namn: Ali\\\nÅlder: 48\n\nNästa");
        assertThat(Wikitext.lineBreaks("A<br />B")).isEqualTo("A\\\nB");
        assertThat(Wikitext.lineBreaks("Slut<br>")).isEqualTo("Slut");
        assertThat(Wikitext.lineBreaks("| Tryckeri | Elanders<br>IT Grafiska |")).isEqualTo("| Tryckeri | Elanders IT Grafiska |");
    }
}
