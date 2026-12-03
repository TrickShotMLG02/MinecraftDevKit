package com.trickshotmlg.devkit.config.yaml;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class YamlDefaultsUpdaterTest {
    @TempDir Path temp;

    @Test void preservesCommentsOrderValuesAndCrLfWhileAddingNestedAndRootDefaults() throws Exception {
        Path file = temp.resolve("config.yml");
        String original = "# header\r\nservice:\r\n  enabled: true # chosen\r\n  # keep this comment\r\n  label: 'custom'\r\nother: 4 # end\r\n";
        Files.writeString(file, original);
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("service", Map.of("enabled", false, "interval", 30));
        defaults.put("new-feature", Map.of("enabled", false));
        List<String> added = YamlDefaultsUpdater.update(file, defaults);
        String result = Files.readString(file);
        assertEquals(List.of("service.interval", "new-feature"), added);
        assertTrue(result.contains("# header\r\nservice:\r\n  enabled: true # chosen\r\n  # keep this comment\r\n  label: 'custom'\r\n"));
        assertTrue(result.contains("  interval: 30\r\n"));
        assertTrue(result.contains("other: 4 # end\r\n"));
        assertTrue(result.contains("new-feature:\r\n  enabled: false\r\n"));
        assertEquals(List.of(), YamlDefaultsUpdater.update(file, defaults));
        assertEquals(result, Files.readString(file));
    }

    @Test void refusesUnsafeFlowMappingWithoutChangingFile() throws Exception {
        Path file = temp.resolve("config.yml");
        String text = "service: {enabled: true} # important\n";
        Files.writeString(file, text);
        assertThrows(IOException.class, () -> YamlDefaultsUpdater.update(file, Map.of("service", Map.of("interval", 30))));
        assertEquals(text, Files.readString(file));
    }

    @Test void rejectsDuplicateKeysAndScalarMappingConflictWithoutChangingFile() throws Exception {
        Path file = temp.resolve("config.yml");
        String duplicate = "service: 1\nservice: 2\n";
        Files.writeString(file, duplicate);
        assertThrows(IOException.class, () -> YamlDefaultsUpdater.update(file, Map.of("missing", true)));
        assertEquals(duplicate, Files.readString(file));
        String scalar = "service: off # retained\n";
        Files.writeString(file, scalar);
        assertThrows(IOException.class, () -> YamlDefaultsUpdater.update(file, Map.of("service", Map.of("enabled", false))));
        assertEquals(scalar, Files.readString(file));
    }

    @Test void handlesUnicodeAndMissingFinalNewline() throws Exception {
        Path file = temp.resolve("config.yml");
        Files.writeString(file, "name: '中央' # selected", StandardCharsets.UTF_8);
        assertEquals(List.of("enabled"), YamlDefaultsUpdater.update(file, Map.of("enabled", false)));
        assertEquals("name: '中央' # selected\nenabled: false\n", Files.readString(file));
    }

    @Test void addsNestedAndRootKeysAtSameEndOfFileBoundary() throws Exception {
        Path file = temp.resolve("config.yml");
        Files.writeString(file, "service:\n  enabled: true\n");
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("service", Map.of("interval", 30));
        defaults.put("another", false);
        YamlDefaultsUpdater.update(file, defaults);
        assertEquals("service:\n  enabled: true\n  interval: 30\nanother: false\n", Files.readString(file));
    }

    @Test void refusesAnchorsAndAliasesWithoutChangingTheFile() throws Exception {
        Path file = temp.resolve("config.yml");
        String text = "defaults: &shared\n  value: 1\ncopy: *shared\n";
        Files.writeString(file, text);
        assertThrows(IOException.class, () -> YamlDefaultsUpdater.update(file, Map.of("new", true)));
        assertEquals(text, Files.readString(file));
    }

    @Test void preservesMultilineValuesAndSiblingComments() throws Exception {
        Path file = temp.resolve("config.yml");
        String text = "service:\n  message: |\n    Hello 🌍\n    second line\n# next section\nother: 'yes'\n";
        Files.writeString(file, text);
        YamlDefaultsUpdater.update(file, Map.of("service", Map.of("enabled", false)));
        String result = Files.readString(file);
        assertTrue(result.contains("  message: |\n    Hello 🌍\n    second line\n"));
        assertTrue(result.contains("# next section\nother: 'yes'\n"));
        assertTrue(result.contains("  enabled: false\n"));
    }
}
