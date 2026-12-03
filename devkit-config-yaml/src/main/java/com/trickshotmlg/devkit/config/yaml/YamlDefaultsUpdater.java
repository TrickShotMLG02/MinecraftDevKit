package com.trickshotmlg.devkit.config.yaml;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Adds missing values to a block-style YAML mapping while retaining existing source text.
 * Existing values, comments, ordering, scalar styles and line endings are not rewritten.
 * Unsupported structures are rejected before the original file is changed.
 */
public final class YamlDefaultsUpdater {
    private YamlDefaultsUpdater() { }

    /**
     * Adds defaults that are absent from {@code file}. Nested maps describe mapping sections;
     * lists and scalars are copied as values. Existing values always win.
     * The update uses a same-directory atomic replacement and rejects concurrent file changes.
     *
     * @param file existing UTF-8 YAML document
     * @param defaults defaults to add, in insertion order
     * @return paths that were added
     * @throws IOException if the input is invalid, an update is unsafe, or persistence fails
     */
    public static List<String> update(Path file, Map<String, ?> defaults) throws IOException {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(defaults, "defaults");
        Path target = file.toAbsolutePath().normalize();
        byte[] original = Files.readAllBytes(target);
        if (original.length > YamlConfigFile.DEFAULT_MAX_BYTES) throw new IOException("Configuration exceeds size limit");
        String source = new String(original, StandardCharsets.UTF_8);
        if (!Arrays.equals(original, source.getBytes(StandardCharsets.UTF_8))) throw new IOException("Configuration is not valid UTF-8");
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(32);
        options.setCodePointLimit((int) YamlConfigFile.DEFAULT_MAX_BYTES);
        Yaml parser = new Yaml(new SafeConstructor(options));
        try {
            Object before = parser.load(source); // Validate duplicate keys, aliases and the whole document.
            Node root = parser.compose(new StringReader(source));
            if (!(root instanceof MappingNode mapping)) throw new IOException("Configuration root must be a mapping");
            rejectAnchors(root, new java.util.IdentityHashMap<>());
            List<Insertion> insertions = new ArrayList<>();
            List<String> added = new ArrayList<>();
            collect(source, mapping, defaults, "", insertions, added);
            if (insertions.isEmpty()) return List.of();
            java.util.Collections.reverse(insertions);
            insertions.sort(Comparator.comparingInt(Insertion::offset).reversed());
            StringBuilder result = new StringBuilder(source);
            for (Insertion insertion : insertions) result.insert(insertion.offset(), insertion.text());
            String updated = result.toString();
            Object after = parser.load(updated);
            if (!preserves(before, after)) throw new IOException("Update would change existing configuration values");
            byte[] bytes = updated.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > YamlConfigFile.DEFAULT_MAX_BYTES) throw new IOException("Updated configuration exceeds size limit");
            Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString() + ".", ".tmp");
            try {
                Files.write(temporary, bytes);
                if (!Arrays.equals(original, Files.readAllBytes(target))) throw new IOException("Configuration changed during update");
                try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (AtomicMoveNotSupportedException unsupported) { throw new IOException("Atomic configuration replacement is unavailable", unsupported); }
            } finally { Files.deleteIfExists(temporary); }
            return List.copyOf(added);
        } catch (IOException failure) { throw failure; }
        catch (RuntimeException failure) { throw new IOException("Cannot safely update YAML configuration", failure); }
    }

    private static boolean preserves(Object before, Object after) {
        if (before instanceof Map<?, ?> oldMap) {
            if (!(after instanceof Map<?, ?> newMap)) return false;
            for (var entry : oldMap.entrySet()) {
                if (!newMap.containsKey(entry.getKey()) || !preserves(entry.getValue(), newMap.get(entry.getKey()))) return false;
            }
            return true;
        }
        return Objects.equals(before, after);
    }

    private static void rejectAnchors(Node node, java.util.IdentityHashMap<Node, Boolean> seen) throws IOException {
        if (seen.put(node, Boolean.TRUE) != null || node.getAnchor() != null)
            throw new IOException("Anchors and aliases are not supported for text-preserving updates");
        if (node instanceof MappingNode mapping) {
            for (NodeTuple entry : mapping.getValue()) {
                rejectAnchors(entry.getKeyNode(), seen);
                rejectAnchors(entry.getValueNode(), seen);
            }
        } else if (node instanceof org.yaml.snakeyaml.nodes.SequenceNode sequence) {
            for (Node item : sequence.getValue()) rejectAnchors(item, seen);
        }
    }

    private static void collect(String source, MappingNode mapping, Map<String, ?> defaults, String prefix,
                                List<Insertion> insertions, List<String> added) throws IOException {
        Map<String, Node> existing = new LinkedHashMap<>();
        for (NodeTuple entry : mapping.getValue()) {
            if (!(entry.getKeyNode() instanceof ScalarNode key) || !key.getTag().equals(org.yaml.snakeyaml.nodes.Tag.STR))
                throw new IOException("Only string configuration keys are supported");
            if (existing.put(key.getValue(), entry.getValueNode()) != null) throw new IOException("Duplicate YAML key");
        }
        Map<String, Object> missing = new LinkedHashMap<>();
        for (Map.Entry<String, ?> entry : defaults.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "default key");
            if (key.isEmpty() || key.indexOf('.') >= 0) throw new IOException("Default keys must be nonempty and contain no dots");
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            Node value = existing.get(key);
            if (value == null) { missing.put(key, entry.getValue()); added.add(path); }
            else if (entry.getValue() instanceof Map<?, ?> nested) {
                if (!(value instanceof MappingNode child)) throw new IOException("Existing value is not a mapping: " + path);
                Map<String, Object> normalized = new LinkedHashMap<>();
                for (Map.Entry<?, ?> item : nested.entrySet()) {
                    if (!(item.getKey() instanceof String name)) throw new IOException("Default keys must be strings");
                    normalized.put(name, item.getValue());
                }
                collect(source, child, normalized, path, insertions, added);
            }
        }
        if (missing.isEmpty()) return;
        if (mapping.getFlowStyle() == DumperOptions.FlowStyle.FLOW) throw new IOException("Cannot insert values into a flow-style mapping: " + prefix);
        int column = mapping.getStartMark().getColumn();
        int mark = source.offsetByCodePoints(0, mapping.getEndMark().getIndex());
        int offset = mark;
        while (offset > 0 && source.charAt(offset - 1) != '\n' && source.charAt(offset - 1) != '\r') offset--;
        if (offset != mark && !source.substring(offset, mark).isBlank()) {
            if (mark == source.length()) offset = mark;
            else throw new IOException("Cannot safely locate mapping boundary: " + prefix);
        }
        // Keep comments at the following outer indentation attached to the following section.
        if (column > 0 && offset < source.length()) {
            while (offset > 0) {
                int end = offset;
                while (end > 0 && (source.charAt(end - 1) == '\n' || source.charAt(end - 1) == '\r')) end--;
                int start = end;
                while (start > 0 && source.charAt(start - 1) != '\n' && source.charAt(start - 1) != '\r') start--;
                String line = source.substring(start, end);
                int indentation = 0;
                while (indentation < line.length() && line.charAt(indentation) == ' ') indentation++;
                if (indentation >= column || indentation == line.length() || line.charAt(indentation) != '#') break;
                offset = start;
            }
        }
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setAllowUnicode(true);
        String newline = source.contains("\r\n") ? "\r\n" : "\n";
        String dumped = new Yaml(options).dump(missing);
        StringBuilder text = new StringBuilder();
        if (offset > 0 && source.charAt(offset - 1) != '\n' && source.charAt(offset - 1) != '\r') text.append(newline);
        for (String line : dumped.split("\\n")) if (!line.isEmpty()) text.append(" ".repeat(column)).append(line).append(newline);
        insertions.add(new Insertion(offset, text.toString()));
    }

    private record Insertion(int offset, String text) { }
}
