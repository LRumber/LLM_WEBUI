package com.lmplatform.workshop;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

record SkillArchive(String name, byte[] bytes, String sha256, String instructions) {
    static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final int MAX_EXPANDED_BYTES = 20 * 1024 * 1024;
    private static final Pattern NAME = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final Pattern FRONTMATTER = Pattern.compile("\\A\\ufeff?---\\R(.*?)^---[ \\t]*(?:\\R|\\z)", Pattern.DOTALL | Pattern.MULTILINE);

    static SkillArchive read(byte[] zip) {
        if (zip.length > MAX_BYTES) throw new IllegalArgumentException("Skill ZIP 不能超过 5 MB");
        var canonical = new ByteArrayOutputStream();
        Set<String> paths = new HashSet<>();
        Set<String> files = new HashSet<>();
        String root = null;
        String skillName = null;
        String instructions = null;
        int remaining = MAX_EXPANDED_BYTES;
        try (var input = new ZipInputStream(new ByteArrayInputStream(zip));
             var output = new ZipOutputStream(canonical)) {
            for (ZipEntry entry; (entry = input.getNextEntry()) != null;) {
                String path = entry.getName();
                boolean directory = entry.isDirectory();
                String normalized = directory ? path.substring(0, path.length() - 1) : path;
                String[] parts = normalized.split("/", -1);
                for (String part : parts) {
                    if (part.isBlank() || part.equals(".") || part.endsWith(".") || part.endsWith(" ")
                            || part.matches(".*[\\\\:<>\"|?*\\p{Cntrl}].*")
                            || part.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?")) {
                        throw new IllegalArgumentException("Skill ZIP 含不安全的文件名");
                    }
                }
                if (root == null) root = parts[0];
                if (paths.size() >= 200 || path.length() > 240 || !paths.add(normalized.toLowerCase(Locale.ROOT))
                        || !root.equals(parts[0]) || (!directory && parts.length < 2)) {
                    throw new IllegalArgumentException("Skill ZIP 应只包含一个技能目录，且文件名不能重复");
                }
                boolean entrypoint = parts.length == 2 && parts[1].equals("SKILL.md") && !directory;
                if (!directory) files.add(normalized.toLowerCase(Locale.ROOT));
                byte[] content = input.readNBytes(Math.min(remaining, entrypoint ? 64 * 1024 : remaining) + 1);
                if (content.length > remaining || (entrypoint && content.length > 64 * 1024) || (directory && content.length != 0)) {
                    throw new IllegalArgumentException("Skill ZIP 展开后过大或目录格式有误");
                }
                remaining -= content.length;
                if (entrypoint) {
                    instructions = new String(content, StandardCharsets.UTF_8);
                    var metadata = FRONTMATTER.matcher(instructions);
                    if (!metadata.find()) throw new IllegalArgumentException("SKILL.md 缺少 YAML 元数据");
                    var options = new LoaderOptions();
                    options.setAllowDuplicateKeys(false);
                    options.setMaxAliasesForCollections(0);
                    options.setNestingDepthLimit(12);
                    Object fields = new Yaml(new SafeConstructor(options)).load(metadata.group(1));
                    if (!(fields instanceof Map<?, ?> data) || !root.equals(data.get("name"))
                            || root.length() > 64 || !NAME.matcher(root).matches()
                            || !(data.get("description") instanceof String description)
                            || description.isBlank() || description.length() > 1024) {
                        throw new IllegalArgumentException("SKILL.md 需要与目录同名的 name 和非空 description");
                    }
                    skillName = root;
                }
                var cleanEntry = new ZipEntry(path);
                cleanEntry.setTime(0);
                output.putNextEntry(cleanEntry);
                output.write(content);
                output.closeEntry();
            }
        } catch (IOException | YAMLException exception) {
            throw new IllegalArgumentException("无法读取 Skill ZIP", exception);
        }
        if (skillName == null) throw new IllegalArgumentException("缺少 技能目录/SKILL.md");
        for (String path : paths) {
            int slash = path.lastIndexOf('/');
            while (slash > 0) {
                String parent = path.substring(0, slash);
                if (files.contains(parent)) {
                    throw new IllegalArgumentException("Skill ZIP 的文件与目录重名");
                }
                slash = parent.lastIndexOf('/');
            }
        }
        byte[] bytes = canonical.toByteArray();
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("规范化后的 Skill ZIP 不能超过 5 MB");
        try {
            return new SkillArchive(skillName, bytes, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), instructions);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

}
