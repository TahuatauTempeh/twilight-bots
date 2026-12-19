package com.twilight.bots.companion.survival;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NbtBlueprintTest {

    private static CompoundTag sampleStructureTag() {
        CompoundTag root = new CompoundTag();
        ListTag size = new ListTag();
        size.add(IntTag.valueOf(3));
        size.add(IntTag.valueOf(3));
        size.add(IntTag.valueOf(3));
        root.put("size", size);

        ListTag palette = new ListTag();
        palette.add(paletteEntry("minecraft:oak_planks", Map.of()));
        palette.add(paletteEntry("minecraft:oak_door", Map.of("half", "lower", "facing", "north")));
        palette.add(paletteEntry("minecraft:oak_door", Map.of("half", "upper", "facing", "north")));
        palette.add(paletteEntry("minecraft:wall_torch", Map.of("facing", "south")));
        palette.add(paletteEntry("minecraft:structure_void", Map.of()));
        palette.add(paletteEntry("minecraft:glass_pane", Map.of()));
        root.put("palette", palette);

        ListTag blocks = new ListTag();
        blocks.add(blockEntry(0, 0, 0, 0)); // oak_planks
        blocks.add(blockEntry(1, 1, 0, 2)); // oak_door upper (placed higher first in NBT)
        blocks.add(blockEntry(1, 0, 0, 1)); // oak_door lower
        blocks.add(blockEntry(2, 1, 1, 3)); // wall_torch -> torch
        blocks.add(blockEntry(0, 1, 0, 4)); // structure_void -> skipped
        blocks.add(blockEntry(2, 1, 0, 5)); // glass_pane
        root.put("blocks", blocks);
        return root;
    }

    private static CompoundTag paletteEntry(String name, Map<String, String> props) {
        CompoundTag entry = new CompoundTag();
        entry.putString("Name", name);
        if (!props.isEmpty()) {
            CompoundTag pTag = new CompoundTag();
            props.forEach(pTag::putString);
            entry.put("Properties", pTag);
        }
        return entry;
    }

    private static CompoundTag blockEntry(int x, int y, int z, int state) {
        CompoundTag entry = new CompoundTag();
        entry.putInt("state", state);
        ListTag pos = new ListTag();
        pos.add(IntTag.valueOf(x));
        pos.add(IntTag.valueOf(y));
        pos.add(IntTag.valueOf(z));
        entry.put("pos", pos);
        return entry;
    }

    @Test
    void parsesNbtDeduplicatingDoorsNormalizingTorchesAndSortingBottomToTop() {
        NbtBlueprint bp = NbtBlueprint.parseFromTag("custom:test_hut", "Test Hut", true, sampleStructureTag());
        assertEquals("3x3x3", bp.dimensionsLabel());
        // structure_void skipped -> 5 block placements remain
        assertEquals(5, bp.blocks().size());
        // Sorted bottom-to-top (Y=0 before Y=1)
        assertEquals(0, bp.blocks().get(0).relativePos().getY());
        assertEquals(0, bp.blocks().get(1).relativePos().getY());
        assertEquals(1, bp.blocks().get(2).relativePos().getY());
        // Door counted only ONCE (half=lower), wall_torch -> torch
        assertEquals(1, bp.requiredItems().get("oak_door"));
        assertEquals(1, bp.requiredItems().get("torch"));
        assertEquals(1, bp.requiredItems().get("oak_planks"));
        assertEquals(1, bp.requiredItems().get("glass_pane"));
        assertEquals(4, bp.totalBlocks());
    }

    @Test
    void loadsBuiltinVanillaVillageHousesAndCustomDeviceNbt(@TempDir Path tempDir) throws Exception {
        Path customFile = tempDir.resolve("my_cozy_house.nbt");
        NbtIo.writeCompressed(sampleStructureTag(), customFile);

        List<NbtBlueprint> all = NbtBlueprintLibrary.listAll(tempDir);
        assertTrue(all.stream().anyMatch(b -> b.customFile() && b.id().equals("custom:my_cozy_house")
                && b.displayName().equals("My Cozy House")));
        var taiga = all.stream().filter(b -> b.id().equals("vanilla:taiga_cabin")).findFirst().orElseThrow();
        assertTrue(!taiga.customFile() && taiga.totalBlocks() > 20,
                () -> "Taiga cabin size=" + taiga.dimensionsLabel()
                        + " blocks=" + taiga.blocks().size()
                        + " total=" + taiga.totalBlocks()
                        + " items=" + taiga.requiredItems());
        assertTrue(all.stream().anyMatch(b -> !b.customFile() && b.id().equals("vanilla:plains_small")
                && b.totalBlocks() > 20));
    }

    @Test
    void analyzesMissingMaterialsAndPlansGatherSmeltCraftSteps() {
        NbtBlueprint bp = NbtBlueprint.parseFromTag("custom:test_hut", "Test Hut", true, sampleStructureTag());
        BuildMaterialPlanner.MaterialReport partial = BuildMaterialPlanner.analyze(
                bp, Map.of("oak_planks", 1, "torch", 1)
        );
        assertFalse(partial.isReady());
        assertEquals(4, partial.totalRequired());
        assertEquals(2, partial.totalHave());
        assertEquals(2, partial.totalMissing());

        var steps = BuildMaterialPlanner.planPrepSteps(bp, partial, new BlockPos(10, 64, 10), Direction.NORTH);
        assertTrue(steps.stream().anyMatch(s -> "mine".equals(s.action()) && s.arg().contains("sand")));
        assertTrue(steps.stream().anyMatch(s -> "smelt".equals(s.action()) && s.arg().contains("sand")));
        assertTrue(steps.stream().anyMatch(s -> "craft".equals(s.action()) && s.arg().contains("oak_door")));
        assertEquals("build_nbt_ready", steps.getLast().action());
    }
}
