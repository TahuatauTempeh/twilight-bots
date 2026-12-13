package com.twilight.bots.companion.survival;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Discovers and loads `.nbt` house blueprints from both:
 * 1. The user's device folder (`config/twilight-bots/blueprints/*.nbt`)
 * 2. Minecraft's built-in village house `.nbt` templates (`data/minecraft/structure/village/...`)
 */
public final class NbtBlueprintLibrary {
    private static final Logger LOGGER = LoggerFactory.getLogger(NbtBlueprintLibrary.class);

    public record BuiltinEntry(String id, String displayName, String resourcePath) {
    }

    private static final List<BuiltinEntry> BUILTIN_HOUSES = List.of(
            new BuiltinEntry("vanilla:plains_small", "Plains Small House",
                    "/data/minecraft/structure/village/plains/houses/plains_small_house_1.nbt"),
            new BuiltinEntry("vanilla:plains_medium", "Plains Medium House",
                    "/data/minecraft/structure/village/plains/houses/plains_medium_house_1.nbt"),
            new BuiltinEntry("vanilla:plains_big", "Plains Big House",
                    "/data/minecraft/structure/village/plains/houses/plains_big_house_1.nbt"),
            new BuiltinEntry("vanilla:plains_armorer", "Plains Blacksmith",
                    "/data/minecraft/structure/village/plains/houses/plains_armorer_house_1.nbt"),
            new BuiltinEntry("vanilla:taiga_cabin", "Taiga Log Cabin",
                    "/data/minecraft/structure/village/taiga/houses/taiga_small_house_1.nbt"),
            new BuiltinEntry("vanilla:taiga_medium", "Taiga Medium Cabin",
                    "/data/minecraft/structure/village/taiga/houses/taiga_medium_house_1.nbt"),
            new BuiltinEntry("vanilla:snowy_cottage", "Snowy Cottage",
                    "/data/minecraft/structure/village/snowy/houses/snowy_small_house_1.nbt"),
            new BuiltinEntry("vanilla:savanna_house", "Savanna House",
                    "/data/minecraft/structure/village/savanna/houses/savanna_small_house_1.nbt"),
            new BuiltinEntry("vanilla:desert_house", "Desert House",
                    "/data/minecraft/structure/village/desert/houses/desert_small_house_1.nbt")
    );

    private static final Map<String, NbtBlueprint> CACHE = new LinkedHashMap<>();

    private NbtBlueprintLibrary() {
    }

    public static Path getBlueprintsDir() {
        try {
            return FabricLoader.getInstance().getConfigDir()
                    .resolve("twilight-bots")
                    .resolve("blueprints");
        } catch (Throwable ignored) {
            return Path.of("config", "twilight-bots", "blueprints");
        }
    }

    public static Path ensureBlueprintsDirExists() {
        Path dir = getBlueprintsDir();
        try {
            Files.createDirectories(dir);
            Path guide = dir.resolve("README.txt");
            if (!Files.exists(guide)) {
                String note = "Drop any Minecraft Structure Block (.nbt) house files into this folder!\n"
                        + "Then press G -> Housing (or K -> Housing) in-game to inspect materials and have\n"
                        + "your companion gather missing blocks and build it for you.\n";
                Files.writeString(guide, note, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            LOGGER.warn("Could not initialize blueprints folder {}: {}", dir, e.getMessage());
        }
        return dir;
    }

    public static synchronized List<NbtBlueprint> listAll() {
        return listAll(ensureBlueprintsDirExists());
    }

    public static synchronized List<NbtBlueprint> listAll(Path customDir) {
        CACHE.clear();
        List<NbtBlueprint> result = new ArrayList<>();

        for (NbtBlueprint custom : loadCustomFromDirectory(customDir)) {
            CACHE.put(custom.id(), custom);
            result.add(custom);
        }

        for (BuiltinEntry entry : BUILTIN_HOUSES) {
            loadBuiltin(entry).ifPresent(bp -> {
                CACHE.put(bp.id(), bp);
                result.add(bp);
            });
        }
        return result;
    }

    public static List<NbtBlueprint> loadCustomFromDirectory(Path customDir) {
        List<NbtBlueprint> out = new ArrayList<>();
        if (customDir == null || !Files.isDirectory(customDir)) {
            return out;
        }
        try (Stream<Path> stream = Files.list(customDir)) {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".nbt"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
            for (Path file : files) {
                loadCustomFile(file).ifPresent(out::add);
            }
        } catch (IOException e) {
            LOGGER.warn("Failed listing custom .nbt blueprints in {}: {}", customDir, e.getMessage());
        }
        return out;
    }

    public static Optional<NbtBlueprint> findByIdOrName(String rawQuery) {
        return findByIdOrName(rawQuery, ensureBlueprintsDirExists());
    }

    public static Optional<NbtBlueprint> findByIdOrName(String rawQuery, Path customDir) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return Optional.empty();
        }
        List<NbtBlueprint> all = listAll(customDir);
        String q = rawQuery.trim().toLowerCase(Locale.ROOT);
        String normQ = q.replace('-', '_').replaceAll("\\s+", "_");

        for (NbtBlueprint bp : all) {
            if (bp.id().equalsIgnoreCase(q) || bp.id().equalsIgnoreCase(normQ)) {
                return Optional.of(bp);
            }
            String shortId = stripPrefix(bp.id());
            if (shortId.equals(q) || shortId.equals(normQ)) {
                return Optional.of(bp);
            }
        }
        for (NbtBlueprint bp : all) {
            String shortId = stripPrefix(bp.id());
            String cleanDisplay = bp.displayName().toLowerCase(Locale.ROOT);
            if (shortId.contains(normQ) || cleanDisplay.contains(q)) {
                return Optional.of(bp);
            }
        }
        return Optional.empty();
    }

    public static Optional<NbtBlueprint> loadCustomFile(Path path) {
        String fileName = path.getFileName().toString();
        String stem = fileName.substring(0, fileName.length() - 4);
        String id = "custom:" + stem.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_\\s-]", "")
                .replace('-', '_')
                .replaceAll("\\s+", "_");
        String displayName = toTitleCase(stem);
        try {
            CompoundTag tag = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
            return Optional.of(NbtBlueprint.parseFromTag(id, displayName, true, tag));
        } catch (IOException e) {
            LOGGER.warn("Failed reading custom .nbt blueprint {}: {}", path, e.getMessage());
            return Optional.empty();
        }
    }

    public static Optional<NbtBlueprint> loadBuiltin(BuiltinEntry entry) {
        String withSlash = entry.resourcePath();
        String withoutSlash = withSlash.startsWith("/") ? withSlash.substring(1) : withSlash;
        InputStream stream = Blocks.class.getResourceAsStream(withSlash);
        if (stream == null) {
            stream = NbtBlueprintLibrary.class.getResourceAsStream(withSlash);
        }
        if (stream == null) {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            if (cl != null) {
                stream = cl.getResourceAsStream(withoutSlash);
            }
        }
        if (stream == null) {
            return Optional.empty();
        }
        try (InputStream s = stream) {
            CompoundTag tag = NbtIo.readCompressed(s, NbtAccounter.unlimitedHeap());
            return Optional.of(NbtBlueprint.parseFromTag(entry.id(), entry.displayName(), false, tag));
        } catch (IOException e) {
            LOGGER.warn("Failed reading built-in .nbt blueprint {}: {}", entry.resourcePath(), e.getMessage());
            return Optional.empty();
        }
    }

    private static String stripPrefix(String id) {
        int idx = id.indexOf(':');
        return (idx >= 0 ? id.substring(idx + 1) : id).toLowerCase(Locale.ROOT);
    }

    private static String toTitleCase(String raw) {
        String spaced = raw.replace('_', ' ').replace('-', ' ').trim();
        if (spaced.isEmpty()) return "Custom House";
        StringBuilder sb = new StringBuilder();
        for (String word : spaced.split("\\s+")) {
            if (word.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(word.charAt(0)));
            if (word.length() > 1) {
                sb.append(word.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return sb.toString();
    }
}
