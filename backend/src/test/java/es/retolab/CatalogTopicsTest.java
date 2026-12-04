package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class CatalogTopicsTest {
    @Test
    void groupsOfficialNamesAndUsesTheStrongerTechniqueForTheProvisionalLevel() {
        var metadata = CatalogTopics.from(List.of(new CatalogTopics.Category(6, "Bucles simples"),
                new CatalogTopics.Category(31, "Programación dinámica")), OffsetDateTime.now(), null);
        assertThat(metadata.concepts()).containsExactly("Bucles", "Bucles simples", "Programación dinámica");
        assertThat(metadata.estimate().level()).isEqualTo(5);
        assertThat(metadata.estimate().confidence()).isEqualTo(Practice.Confidence.BAJA);
        assertThat(metadata.estimate().reason()).contains("Programación dinámica");
    }

    @Test
    void keepsSearchableLabelsEvenWithoutEnoughEvidenceForALevel() {
        var metadata = CatalogTopics.from(List.of(new CatalogTopics.Category(25, "Ad-hoc"),
                new CatalogTopics.Category(42, "Otras")), OffsetDateTime.now(), null);
        assertThat(metadata.concepts()).containsExactly("Ad-hoc", "Matemáticas");
        assertThat(metadata.estimate()).isNull();
    }
}
