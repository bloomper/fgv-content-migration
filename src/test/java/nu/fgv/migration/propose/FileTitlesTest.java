package nu.fgv.migration.propose;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FileTitlesTest {

    @Test
    void aLabelIsWhatTheNameSaysBeyondTheYearAndTheSpex() {
        assertThat(FileTitles.label("2013_Bellman_akt1", List.of("Bellman"))).isEqualTo("Akt 1");
        assertThat(FileTitles.label("1971_Noak_nyuppsattning_1986_akt1-2", List.of("Noak"))).isEqualTo("Akt 1–2");
        assertThat(FileTitles.label("2003_Gagarin_(nyupp2013)_akt2", List.of("Gagarin"))).isEqualTo("Akt 2");
        assertThat(FileTitles.label("1950_Caesarion_nyuppsattning_2008_bonus", List.of("Cæsarion"))).isEqualTo("Bonus");
        assertThat(FileTitles.label("2003_MataHari_smygprem", List.of("Mata Hari"))).isEqualTo("Smygprem");
        assertThat(FileTitles.label("1954_Henrik_VIII_tv_1965", List.of("Henrik 8"))).isEqualTo("Tv 1965");
        assertThat(FileTitles.label("Nobel - ett spexår", List.of("Nobel"))).isEqualTo("Ett spexår");
        assertThat(FileTitles.label("Tango bakifrån", List.of("Ask och Embla"))).isEqualTo("Tango bakifrån");
    }

    @Test
    void aNameThatOnlyHoldsTheSpexOrACameraNumberHasNoLabel() {
        assertThat(FileTitles.label("2005_Arthur", List.of("Arthur"))).isNull();
        assertThat(FileTitles.label("IMG_0429", List.of("Ask och Embla"))).isNull();
        assertThat(FileTitles.label("MVI_0005", List.of("Nobel"))).isNull();
        assertThat(FileTitles.label("6L7A1731", List.of("Ask och Embla"))).isNull();
        assertThat(FileTitles.label("20250407_115341", List.of("Ask och Embla"))).isNull();
        assertThat(FileTitles.label("Film 2021-02-20 kl. 22.17", List.of("Aristoteles"))).isNull();
    }

    @Test
    void cameraNamesAreRecognisedAndRealNamesAreNot() {
        assertThat(FileTitles.cameraName("DSC00123")).isTrue();
        assertThat(FileTitles.cameraName("PXL_20250407_115341123")).isTrue();
        assertThat(FileTitles.cameraName("Final final dansvideo")).isFalse();
        assertThat(FileTitles.cameraName("Muvighet Bakifrån1")).isFalse();
        assertThat(FileTitles.cameraName("Nobel_Master_v019")).isFalse();
    }

    @Test
    void humanizeMakesUnderscoresSpaces() {
        assertThat(FileTitles.humanize("Manus_1948_Bojan__Akt_III")).isEqualTo("Manus 1948 Bojan Akt III");
    }
}
