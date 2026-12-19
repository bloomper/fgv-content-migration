package nu.fgv.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RulesTest {

    @TempDir
    Path work;

    private Rules rules() {
        return new Rules(new MigrationProperties(Path.of("/archive"), work, "", "", "", Map.of(), "", 0.82, 200));
    }

    /** Pretends Spexipedia's character image and scenography kinds are these, and nothing else is a kind. */
    private static boolean known(final String target, final String kind) {
        return "spexipedia.characterImage".equals(target) && Set.of("skisser", "sminkskisser").contains(kind.toLowerCase())
               || "spexipedia.scenography".equals(target) && Set.of("fond", "scen", "rekvisita").contains(kind.toLowerCase());
    }

    private String target(final String path) {
        return rules().place(path, RulesTest::known).map(p -> p.rule().target()).orElse("(none)");
    }

    @Test
    void placesFilesByTheFirstRuleThatMatches() {
        assertThat(target("1987 Montgomery/Allmänt/Information - 1987 Montgomery.xlsx")).isEqualTo("spexipedia.information");
        assertThat(target("1987 Montgomery/Allmänt/Budget 1987.xlsx")).isEqualTo("skip");
        assertThat(target("1987 Montgomery/Affisch/Primär Affisch/1987 Montgomery - Affisch.jpg")).isEqualTo("spexipedia.poster");
        assertThat(target("1987 Montgomery/Rebus/Primär Rebus/Rebus - lösning.jpg")).isEqualTo("spexipedia.rebusSolution");
        assertThat(target("1987 Montgomery/Bilder/Doodles/Primär Doodles/a.jpg")).isEqualTo("skip");
        assertThat(target("1987 Montgomery/Bilder/Fond/a.jpg")).isEqualTo("spexipedia.scenography");
        assertThat(target("1987 Montgomery/Bilder/Övrigt/Rephelg 2/IMG_1.jpg")).isEqualTo("spexgram.album");
        assertThat(target("1. Synopsis/1987 Montgomery.pdf")).isEqualTo("archive.document+spexipedia.synopsis");
        assertThat(target("2. Osorterat／Inskickat/x.jpg")).isEqualTo("skip");
        assertThat(target("1987 Montgomery/Videoinspelning/Buskföreställning/akt1.mp4")).isEqualTo("spexflix.video");
        assertThat(target("3. Sångböcker/Sångbok.pdf")).isEqualTo("archive.document");
        assertThat(target("4. Nytt/x.pdf")).isEqualTo("(none)");
        assertThat(target("2025 Ask Och Embla/Rebus/Primär Lösning/Lösning 1.jpg")).isEqualTo("spexipedia.rebusSolution");
        assertThat(target("2018 Geronimo/2018 Geronimo/Musik/Midi/x.mid")).isEqualTo("archive.arrangement");
        assertThat(target("1. Synopsis/Ansgar/Ansgar.pdf")).isEqualTo("archive.document");
        assertThat(target("2013 Bellman/Allmänt/Direction 2013/Turnéer från 2012/Kalmar/Kalmar Teater.doc"))
                .isEqualTo("spexgram.album+archive.document:document,spreadsheet,text,print");
        assertThat(target("2013 Bellman/Allmänt/Övrigt/Directionen 17-18/Casseur 1718/Casseurstestamente 2015.pdf")).isEqualTo("archive.document");
        assertThat(target("2006 Casanova/Bilder/Övrigt/Sminkningar/a.jpg")).startsWith("spexgram.album+");
        assertThat(target("2025 Ask Och Embla/Teknik/Ljus/Capture/RunAn zip.app/Contents/Info.plist")).isEqualTo("skip");
        assertThat(target("2012 Bröderna Lumière/Manus/Övrigt/Bakgrund/~$kgrund.docx")).isEqualTo("skip");
    }

    @Test
    void placesWhatTheCoverageReviewFound() {
        assertThat(target("2018 Ada Lovelace/Affisch/Övrigt/Affisch Original 2018.pdf")).isEqualTo("archive.document");
        assertThat(target("1979 Nero/Affisch/Övrigt/1979 Nero.psd")).isEqualTo("archive.document");
        assertThat(target("2018 Ada Lovelace/Affisch/Övrigt/Utkast.jpg")).isEqualTo("archive.document");
        assertThat(target("2026 Abraham Lincoln/Affisch/Primär Affisch/Affisch.pdf")).isEqualTo("archive.document");
        assertThat(target("2017 Michelangelo/Manus/Övrigt/Texter/Manussammanfattning.docx")).isEqualTo("archive.document:document,text,image");
        assertThat(target("2018 Geronimo/Allmänt/Författare/Manusutdrag.docx")).isEqualTo("archive.document:document,text");
        assertThat(target("2017 Michelangelo/Allmänt/PR/flyer.pdf")).isEqualTo("archive.document");
        assertThat(target("2012 Bröderna Lumière/Allmänt/PR/Grafik/Karaktarsskisser/Edison.psd")).isEqualTo("archive.document");
        assertThat(target("2020 Carl Von Linn/Allmänt/PR och direction/Poster_spex.png")).isEqualTo("archive.document");
        assertThat(target("2020 Carl Von Linn/Allmänt/PR och direction/Använd INTE/Plansch.pdf")).isEqualTo("skip");
        assertThat(target("2016 Al Capone/Allmänt/PR/Årets västar/Lovisa.png")).isEqualTo("spexgram.album");
        assertThat(target("2025 Ask Och Embla/Allmänt/Allmänt 2025/Infomail 2025/Infomail_28.pdf")).isEqualTo("archive.document");
        assertThat(target("2025 Ask Och Embla/Allmänt/Allmänt 2025/Sångrep 2025/Finska Halvan.pdf")).isEqualTo("archive.document");
        assertThat(target("2025 Ask Och Embla/Allmänt/Ensemblen 2025/Musik 2025/Låtar/Ritualkval.pdf")).isEqualTo("archive.arrangement");
        assertThat(target("2025 Ask Och Embla/Allmänt/Ensemblen 2025/Bilder 2025/Repveckan/IMG_1.jpg")).isEqualTo("spexgram.album");
        assertThat(target("2021 Aristoteles/Program/Övrigt/Profilbilder/Elin.png")).isEqualTo("spexgram.album");
        assertThat(target("2018 Ada Lovelace/Program/Övrigt/Program och redigeringsfiler/Logga.jpg")).isEqualTo("skip");
        assertThat(target("2007 Frankenstein/Karaktärer/Skisser/Övrigt/Otto.psd")).isEqualTo("archive.document");
        assertThat(target("2012 Bröderna Lumière/Bilder/Övrigt/Presentationsbilder/Anne-Marie.psd")).isEqualTo("archive.document");
        assertThat(target("1995 Snorre/Nyuppsättning/Sånghäftet.pdf")).isEqualTo("spexgram.album+spexify.album+archive.document:document,spreadsheet,text,print");
        assertThat(target("1995 Snorre/Musik/Övrigt/Snorrelåtar.xlsx")).isEqualTo("spexify.album+archive.arrangement:document,spreadsheet,text");
        assertThat(target("1995 Snorre/Allmänt/Dansinstruktioner/Final final instruktioner .JPG")).isEqualTo("spexflix.video+spexgram.album");
        assertThat(target("1965 Sven Duva/Manus/Nyuppsättning/Primär Nyuppsättning/Sven Duva manus - nyuppsättning 1993.pdf")).isEqualTo("archive.document:document,text,image");
        assertThat(target("2025 Ask Och Embla/Manus/Spexbeskrivning/25-ord/Kort text.txt")).isEqualTo("archive.document:document,text,image");
        // Still left out: the committees' own papers
        assertThat(target("2013 Bellman/Allmänt/Direction 2013/PR-chef 2013/Brev.doc")).isEqualTo("skip");
        assertThat(target("1995 Snorre/Allmänt/Administration/Ekonomi/Fakturor/Yoin.pdf")).isEqualTo("skip");
    }

    @Test
    void aKindFromThePathMustBeAKindUnlessTheRuleFallsBack() {
        assertThat(target("1987 Montgomery/Karaktärer/Skisser/Primär Skisser/Kung.jpg")).isEqualTo("spexipedia.characterImage");
        // Fotografier is no character image kind, so a later rule takes it
        assertThat(target("1987 Montgomery/Karaktärer/Fotografier/Primär Fotografier/Kung.jpg")).isEqualTo("spexgram.album");

        final Rules.Placement placement = rules().place("1987 Montgomery/Bilder/Övrigt/Rephelg 2/IMG_1.jpg", RulesTest::known).orElseThrow();

        assertThat(placement.text()).isEqualTo("Rephelg 2");
        assertThat(placement.fromPath()).isTrue();
        assertThat(placement.fallback()).isEqualTo("Övrigt");
    }

    @Test
    void readsTheOtherTables() {
        final Rules rules = rules();

        assertThat(rules.informationField("Spexbeskrivning - kort")).contains("shortDescription");
        assertThat(rules.informationField("Rebus - Lösning")).contains("rebusSolutionText");
        assertThat(rules.numberColumn("Kompositör")).contains("credit:Musik");
        assertThat(rules.wikiField("spex", "Première")).contains("premiere");
        assertThat(rules.mediaType("a/b/IMG.JPG")).isEqualTo("image");
    }

    @Test
    void similarityIgnoresCaseAccentsAndPunctuation() {
        assertThat(Text.similarity("Jeanne d'Arc", "Jeanne D Arc")).isEqualTo(1);
        assertThat(Text.similarity("Montgomery", "Montgommery")).isGreaterThan(0.85);
        assertThat(Text.similarity("Bojan", "Montgomery")).isLessThan(0.3);
        assertThat(Text.similarity("Erik XIV", "Erik 14")).isEqualTo(1);
        assertThat(Text.similarity("Cæsarion", "Caesarion")).isEqualTo(1);
        assertThat(Text.key("Karl I i Vill")).isEqualTo("karl i i vill");
    }
}
