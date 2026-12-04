package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

class ImporterTest {
    @Test
    void keepsZipBytesInTheirTextFormAndRejectsAnIncompletePair() throws IOException {
        var sample = Importer.archive(zip(Map.of("sample.in", "á \r\n\t\n", "sample.out", "b \n")));
        assertThat(sample.stdin()).isEqualTo("á \r\n\t\n");
        assertThat(sample.expected()).isEqualTo("b \n");
        assertThat(sample.hash()).isEqualTo(Db.hash("á \r\n\t\n\0b \n"));
        assertThatThrownBy(() -> Importer.archive(zip(Map.of("sample.in", "")))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> Importer.archive(zip(Map.of("sample.in", "A".repeat(65537), "sample.out", ""))))
                .isInstanceOf(IOException.class);
    }

    @Test
    void rejectsInputsOutsideTheCanonicalOfficialStatementRoute() {
        assertThat(Importer.problemId("https://aceptaelreto.com/problem/statement.php?id=595")).isEqualTo(595);
        for (String invalid : new String[]{"https://example.org/problem/statement.php?id=595",
                "https://aceptaelreto.com:443/problem/statement.php?id=595",
                "http://aceptaelreto.com/problem/statement.php?id=595",
                "https://aceptaelreto.com/problem/credits.php?id=595"}) {
            assertThatThrownBy(() -> Importer.problemId(invalid)).isInstanceOf(Api.class);
        }
    }

    private byte[] zip(Map<String, String> files) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
