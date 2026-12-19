package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure OOP material analyzer and auto-prep queue planner for `.nbt` house blueprints.
 * Compares required blocks against companion inventory, reports exact Have vs Missing counts,
 * and queues native Java gather/smelt/craft steps before building.
 */
public final class BuildMaterialPlanner {

    public record MaterialStatus(String itemId, int required, int have, int missing) {
        public boolean satisfied() {
            return missing <= 0;
        }
    }

    public record MaterialReport(
            List<MaterialStatus> entries,
            int totalRequired,
            int totalHave,
            int totalMissing
    ) {
        public boolean isReady() {
            return totalMissing <= 0;
        }

        public String formatChatSummary(String houseName) {
            if (isReady()) {
                return houseName + " needs " + totalRequired + " blocks — all ready in my bag!";
            }
            StringBuilder miss = new StringBuilder();
            int shown = 0;
            for (MaterialStatus st : entries) {
                if (st.missing() <= 0) continue;
                if (shown >= 4) {
                    miss.append(", ...");
                    break;
                }
                if (shown > 0) miss.append(", ");
                miss.append(st.missing()).append(" ").append(st.itemId().replace('_', ' '));
                shown++;
            }
            return houseName + ": have " + totalHave + "/" + totalRequired + " (missing: " + miss + ")";
        }
    }

    private BuildMaterialPlanner() {
    }

    public static MaterialReport analyze(NbtBlueprint blueprint, Map<String, Integer> availableCounts) {
        if (blueprint == null) {
            return new MaterialReport(List.of(), 0, 0, 0);
        }
        Map<String, Integer> inv = availableCounts != null ? availableCounts : Map.of();
        List<MaterialStatus> missingFirst = new ArrayList<>();
        List<MaterialStatus> satisfiedAfter = new ArrayList<>();

        int totalReq = 0;
        int totalHave = 0;
        int totalMissing = 0;

        for (Map.Entry<String, Integer> entry : blueprint.requiredItems().entrySet()) {
            String itemId = entry.getKey();
            int required = Math.max(1, entry.getValue());
            int rawHave = inv.getOrDefault(itemId, 0);
            int cappedHave = Math.min(required, Math.max(0, rawHave));
            int missing = Math.max(0, required - cappedHave);

            totalReq += required;
            totalHave += cappedHave;
            totalMissing += missing;

            MaterialStatus status = new MaterialStatus(itemId, required, rawHave, missing);
            if (missing > 0) {
                missingFirst.add(status);
            } else {
                satisfiedAfter.add(status);
            }
        }

        List<MaterialStatus> ordered = new ArrayList<>(missingFirst.size() + satisfiedAfter.size());
        ordered.addAll(missingFirst);
        ordered.addAll(satisfiedAfter);
        return new MaterialReport(List.copyOf(ordered), totalReq, totalHave, totalMissing);
    }

    /**
     * Generates an ordered sequence of 0-token Java steps to gather, smelt, and craft
     * missing house ingredients, ending with `build_nbt_ready`.
     */
    public static List<CompanionEntity.QueuedStep> planPrepSteps(
            NbtBlueprint blueprint,
            MaterialReport report,
            BlockPos origin,
            Direction facing
    ) {
        List<CompanionEntity.QueuedStep> steps = new ArrayList<>();
        if (blueprint == null || report == null) {
            return steps;
        }
        Direction dir = (facing != null && facing.getAxis().isHorizontal()) ? facing : Direction.SOUTH;
        BlockPos pos = origin != null ? origin : BlockPos.ZERO;

        int rawLogsNeeded = 0;
        String logSpecies = "log";
        int cobbleNeeded = 0;
        int glassNeeded = 0;
        int coalNeeded = 0;
        Map<String, Integer> craftTargets = new LinkedHashMap<>();
        Map<String, Integer> rawMines = new LinkedHashMap<>();

        for (MaterialStatus st : report.entries()) {
            if (st.missing() <= 0) continue;
            String id = st.itemId().toLowerCase(Locale.ROOT);
            int missing = st.missing();

            if (isLogId(id)) {
                rawLogsNeeded += missing;
                if (!id.equals("log")) logSpecies = id;
            } else if (isWoodDerivative(id)) {
                String detectedSpecies = detectWoodSpeciesPrefix(id);
                if (!detectedSpecies.isEmpty() && "log".equals(logSpecies)) {
                    logSpecies = detectedSpecies + "_log";
                }
                int logsForItem = id.endsWith("_planks") ? Math.max(1, (int) Math.ceil(missing / 4.0))
                        : Math.max(1, (int) Math.ceil(missing / 2.0));
                rawLogsNeeded += logsForItem;
                craftTargets.put(id, missing);
            } else if (id.equals("cobblestone") || id.equals("stone")) {
                cobbleNeeded += missing;
            } else if (isStoneDerivative(id)) {
                cobbleNeeded += missing;
                craftTargets.put(id, missing);
            } else if (id.equals("glass") || id.equals("glass_pane")) {
                glassNeeded += id.equals("glass_pane") ? Math.max(1, (int) Math.ceil(missing / 2.0)) : missing;
                if (id.equals("glass_pane")) {
                    craftTargets.put("glass_pane", missing);
                }
            } else if (id.equals("torch")) {
                coalNeeded += Math.max(1, (int) Math.ceil(missing / 4.0));
                rawLogsNeeded += 1;
                craftTargets.put("torch", missing);
            } else if (id.equals("dirt") || id.equals("sand") || id.equals("gravel")
                    || id.equals("sandstone") || id.equals("terracotta")) {
                rawMines.merge(id, missing, Integer::sum);
            }
        }

        if (rawLogsNeeded > 0) {
            steps.add(new CompanionEntity.QueuedStep("mine", logSpecies + " " + clamp(rawLogsNeeded, 4, 48)));
        }
        if (cobbleNeeded > 0) {
            steps.add(new CompanionEntity.QueuedStep("mine", "cobblestone " + clamp(cobbleNeeded, 4, 48)));
        }
        if (glassNeeded > 0) {
            int sandCount = clamp(glassNeeded, 4, 32);
            steps.add(new CompanionEntity.QueuedStep("mine", "sand " + sandCount));
            steps.add(new CompanionEntity.QueuedStep("smelt", "sand " + sandCount));
        }
        if (coalNeeded > 0) {
            steps.add(new CompanionEntity.QueuedStep("mine", "coal_ore " + clamp(coalNeeded, 2, 16)));
        }
        for (Map.Entry<String, Integer> e : rawMines.entrySet()) {
            steps.add(new CompanionEntity.QueuedStep("mine", e.getKey() + " " + clamp(e.getValue(), 2, 32)));
        }
        for (Map.Entry<String, Integer> e : craftTargets.entrySet()) {
            if (steps.size() >= 12) break;
            steps.add(new CompanionEntity.QueuedStep("craft", e.getKey() + " " + Math.min(32, e.getValue())));
        }

        steps.add(new CompanionEntity.QueuedStep(
                "build_nbt_ready",
                blueprint.id() + " " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + dir.getName()
        ));
        return steps;
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private static boolean isLogId(String id) {
        return id.equals("log") || id.endsWith("_log") || id.endsWith("_stem") || id.endsWith("_wood");
    }

    private static boolean isWoodDerivative(String id) {
        return id.endsWith("_planks") || id.endsWith("_stairs") || id.endsWith("_slab")
                || id.endsWith("_door") || id.endsWith("_fence") || id.endsWith("_fence_gate")
                || id.endsWith("_trapdoor") || id.equals("crafting_table") || id.equals("chest")
                || id.equals("barrel") || id.equals("ladder");
    }

    private static boolean isStoneDerivative(String id) {
        return id.equals("cobblestone_stairs") || id.equals("cobblestone_slab")
                || id.equals("cobblestone_wall") || id.equals("stone_bricks")
                || id.equals("stone_brick_stairs") || id.equals("stone_brick_slab")
                || id.equals("furnace") || id.equals("mossy_cobblestone");
    }

    private static String detectWoodSpeciesPrefix(String id) {
        for (String species : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak")) {
            if (id.startsWith(species + "_")) {
                return species;
            }
        }
        return "";
    }
}
