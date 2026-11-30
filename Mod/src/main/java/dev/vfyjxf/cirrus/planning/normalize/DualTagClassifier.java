package dev.vfyjxf.cirrus.planning.normalize;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeTagAssignment;
import dev.vfyjxf.cirrus.api.planning.tag.TagProvenance;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Dual-layer tag classifier producing the 10 human-intuitive {@link CanonicalRecipeTag}s
 * with provenance from Cirrus {@link RecipeSystemTags} + zero-wordlist structural topology
 * (catalytic loops, variant exchange, lexical recolor, product-to-base recycling,
 * resource generation, and reversible packing/unpacking).
 */
public final class DualTagClassifier {

    private static final List<String> dyeColors = List.of(
        "light_blue",
        "light_gray",
        "white",
        "orange",
        "magenta",
        "yellow",
        "lime",
        "pink",
        "gray",
        "cyan",
        "purple",
        "blue",
        "brown",
        "green",
        "red",
        "black"
    );
    private static final List<String[]> dyeColorTokens = dyeColors.stream().map(c -> c.split("_")).toList();
    private static final Set<String> dyeColorWords = dyeColorTokens.stream()
            .flatMap(Arrays::stream)
            .collect(Collectors.toUnmodifiableSet());

    private static final Set<String> recyclingBaseSuffixes = Set.of(
        "ingot",
        "nugget",
        "dust",
        "gem",
        "scrap",
        "shard"
    );
    private static final List<String> recyclingProductTokens = List.of(
        "plate",
        "gear",
        "rod",
        "wire",
        "stick",
        "bolt",
        "ring",
        "spring",
        "foil",
        "sword",
        "pickaxe",
        "axe",
        "shovel",
        "hoe",
        "hammer",
        "paxel",
        "saw",
        "helmet",
        "chestplate",
        "leggings",
        "boots",
        "armor",
        "shield",
        "gloves",
        "glove",
        "pendant",
        "amulet",
        "necklace",
        "bracelet",
        "belt",
        "charm",
        "crown",
        "tooth",
        "relic",
        "trinket",
        "trophy",
        "dagger",
        "blade",
        "spear",
        "staff",
        "wand",
        "can",
        "pipe",
        "casing",
        "tank",
        "cell"
    );

    private DualTagClassifier() {}

    public static List<RecipeTagAssignment> classify(RawRecipeRecord record, boolean mirrorDuplicate, boolean suspectJei) {
        return classify(record, mirrorDuplicate, suspectJei, false);
    }

    public static List<RecipeTagAssignment> classify(
        RawRecipeRecord record,
        boolean mirrorDuplicate,
        boolean suspectJei,
        boolean hasReversePackingPartner
    ) {
        List<RecipeTagAssignment> out = new ArrayList<>(5);
        Set<Namespace> sysTags = record.systemTags();

        if (mirrorDuplicate
                || sysTags.contains(RecipeSystemTags.displayOnly)
                || sysTags.contains(RecipeSystemTags.mirrorDuplicate)) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.junkOrDuplicate,
                    mirrorDuplicate ? TagProvenance.jeiAudit : TagProvenance.systemTag,
                    1.0,
                    mirrorDuplicate ? "cirrus.tag.reason.native_mirror" : "cirrus.tag.reason.display_system"
                )
            );
        } else if (isDebugOrUnobtainableRecipe(record)) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.junkOrDuplicate,
                    TagProvenance.structural,
                    0.95,
                    "cirrus.tag.reason.debug_or_dummy"
                )
            );
        }

        if (suspectJei) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.suspiciousJei,
                    TagProvenance.jeiAudit,
                    0.85,
                    "cirrus.tag.reason.jei_low_fidelity"
                )
            );
        }

        if (sysTags.contains(RecipeSystemTags.resourceGen)) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.resourceGeneration,
                    TagProvenance.systemTag,
                    0.95,
                    "cirrus.tag.reason.resource_gen_system"
                )
            );
        }

        // Structural catalytic/self-multiplying & variant-exchange checks.
        Set<ComponentStackKey> outKeys = new HashSet<>();
        for (RawOutputSlot o : record.outputs()) {
            outKeys.add(o.resource());
        }
        boolean hasConsumed = false;
        boolean catalyticOverlap = false;
        boolean variantExchange = false;
        for (RawIngredientSlot in : record.inputs()) {
            if (!in.catalyst()) {
                hasConsumed = true;
                if (in.candidates().size() == 1 && outKeys.contains(in.candidates().get(0))) {
                    catalyticOverlap = true;
                } else if (in.candidates().size() > 1) {
                    for (ComponentStackKey candidate : in.candidates()) {
                        if (outKeys.contains(candidate)) {
                            variantExchange = true;
                            break;
                        }
                    }
                }
            }
        }
        if (catalyticOverlap) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.catalyticLoop,
                    TagProvenance.structural,
                    0.90,
                    "cirrus.tag.reason.catalytic_overlap"
                )
            );
        } else if (!hasConsumed && !record.outputs().isEmpty()) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.resourceGeneration,
                    TagProvenance.structural,
                    0.80,
                    "cirrus.tag.reason.zero_consumed_input"
                )
            );
        }
        if (variantExchange) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.variantSwap,
                    TagProvenance.structural,
                    0.90,
                    "cirrus.tag.reason.variant_exchange"
                )
            );
        }

        // Structural lexical recolor: colored family member + dye -> another color of the same family.
        if (hasConsumed && isRecolorRecipe(record)) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.recolor,
                    TagProvenance.structural,
                    0.92,
                    "cirrus.tag.reason.recolor_family"
                )
            );
        }

        // Structural recycling: base material (ingot/nugget/dust/gem/scrap/shard) recovered from
        // a crafted product of the same material (plate/gear/tool/armor/...).
        if (hasConsumed && isRecyclingRecipe(record)) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.recycling,
                    TagProvenance.structural,
                    0.88,
                    "cirrus.tag.reason.recycling_product"
                )
            );
        }

        // Structural packing/unpacking: only when a true reverse recipe exists in the catalog
        // (prevents one-way 1 log -> 4 planks from being misclassified as unpacking).
        if (hasReversePackingPartner && record.inputs().size() == 1 && record.outputs().size() == 1) {
            RawIngredientSlot in = record.inputs().get(0);
            RawOutputSlot o = record.outputs().get(0);
            if (!in.catalyst()
                    && in.candidates().size() == 1
                    && !in.candidates().get(0).equals(o.resource())) {
                long a = in.amount();
                long b = o.amount();
                if ((a == 9L && b == 1L) || (a == 1L && b == 9L) || (a == 4L && b == 1L) || (a == 1L && b == 4L)) {
                    out.add(
                        new RecipeTagAssignment(
                            CanonicalRecipeTag.packingUnpacking,
                            TagProvenance.structural,
                            0.75,
                            "cirrus.tag.reason.scaling_ratio"
                        )
                    );
                }
            }
        }

        // Merge any pre-existing canonical tags on the record.
        EnumSet<CanonicalRecipeTag> seen = EnumSet.noneOf(CanonicalRecipeTag.class);
        for (RecipeTagAssignment a : out) {
            seen.add(a.tag());
        }
        for (CanonicalRecipeTag existing : record.canonicalTags()) {
            if (seen.add(existing)) {
                out.add(new RecipeTagAssignment(existing, TagProvenance.rule, 0.90, "cirrus.tag.reason.upstream"));
            }
        }

        if (seen.isEmpty() || (seen.size() == 1 && seen.contains(CanonicalRecipeTag.resourceGeneration))) {
            out.add(
                new RecipeTagAssignment(
                    CanonicalRecipeTag.normalProduction,
                    TagProvenance.structural,
                    0.90,
                    "cirrus.tag.reason.default_production"
                )
            );
        }
        return List.copyOf(out);
    }

    public static Set<CanonicalRecipeTag> tagSet(List<RecipeTagAssignment> assignments) {
        EnumSet<CanonicalRecipeTag> set = EnumSet.noneOf(CanonicalRecipeTag.class);
        for (RecipeTagAssignment a : assignments) {
            set.add(a.tag());
        }
        return set;
    }

    //region lexical structural helpers

    private static boolean isRecolorRecipe(RawRecipeRecord record) {
        for (RawOutputSlot output : record.outputs()) {
            ColoredPath outPath = ColoredPath.parse(output.resource().location());
            if (outPath == null) {
                continue;
            }
            for (RawIngredientSlot input : record.inputs()) {
                if (input.catalyst()) {
                    continue;
                }
                for (ComponentStackKey candidate : input.candidates()) {
                    ColoredPath inPath = ColoredPath.parse(candidate.location());
                    if (inPath != null
                            && !inPath.color().equals(outPath.color())
                            && inPath.base().equals(outPath.base())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isRecyclingRecipe(RawRecipeRecord record) {
        for (RawOutputSlot output : record.outputs()) {
            String material = baseMaterialOf(output.resource().location());
            if (material == null) {
                continue;
            }
            for (RawIngredientSlot input : record.inputs()) {
                if (input.catalyst()) {
                    continue;
                }
                if (input.tagKey().isPresent() && isProductOf(input.tagKey().get().location().getPath(), material)) {
                    return true;
                }
                for (ComponentStackKey candidate : input.candidates()) {
                    ResourceLocation loc = candidate.location();
                    if (loc != null && isProductOf(loc.getPath(), material)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static @Nullable String baseMaterialOf(@Nullable ResourceLocation loc) {
        if (loc == null) {
            return null;
        }
        String path = loc.getPath();
        int slash = path.lastIndexOf('/');
        if (slash >= 0) {
            path = path.substring(slash + 1);
        }
        int underscore = path.lastIndexOf('_');
        if (underscore <= 0) {
            return null;
        }
        String suffix = path.substring(underscore + 1);
        if (!recyclingBaseSuffixes.contains(suffix)) {
            return null;
        }
        return path.substring(0, underscore);
    }

    private static boolean isProductOf(String path, String material) {
        if (!path.contains(material)) {
            return false;
        }
        for (String token : recyclingProductTokens) {
            if (path.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDebugOrUnobtainableRecipe(RawRecipeRecord record) {
        if (record.explicitId().filter(DualTagClassifier::hasStrictDebugMarker).isPresent()) {
            return true;
        }
        for (RawOutputSlot output : record.outputs()) {
            if (hasStrictDebugMarker(output.resource().location())) {
                return true;
            }
        }
        for (RawIngredientSlot input : record.inputs()) {
            if (input.candidates().isEmpty()) {
                continue;
            }
            boolean allCandidatesDebug = true;
            for (ComponentStackKey candidate : input.candidates()) {
                if (!hasStrictDebugMarker(candidate.location())) {
                    allCandidatesDebug = false;
                    break;
                }
            }
            if (allCandidatesDebug) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasStrictDebugMarker(@Nullable ResourceLocation loc) {
        if (loc == null) {
            return false;
        }
        return hasWordToken(loc.getPath(), "debug");
    }

    private static boolean hasWordToken(String path, String target) {
        int start = 0;
        int len = path.length();
        for (int i = 0; i <= len; i++) {
            if (i == len
                    || path.charAt(i) == '/'
                    || path.charAt(i) == '_'
                    || path.charAt(i) == '-'
                    || path.charAt(i) == '.') {
                if (i - start == target.length() && path.regionMatches(start, target, 0, target.length())) {
                    return true;
                }
                start = i + 1;
            }
        }
        return false;
    }

    private record ColoredPath(String color, String base) {

        static @Nullable ColoredPath parse(@Nullable ResourceLocation loc) {
            if (loc == null) {
                return null;
            }
            String[] tokens = loc.getPath().split("_");
            boolean maybeColored = false;
            for (String token : tokens) {
                if (dyeColorWords.contains(token)) {
                    maybeColored = true;
                    break;
                }
            }
            if (!maybeColored) {
                return null;
            }
            for (int c = 0; c < dyeColors.size(); c++) {
                String[] parts = dyeColorTokens.get(c);
                int at = indexOfColor(tokens, parts);
                if (at < 0) {
                    continue;
                }
                StringBuilder base = new StringBuilder(loc.getNamespace()).append(':');
                boolean first = true;
                for (int i = 0; i < tokens.length; i++) {
                    if (i >= at && i < at + parts.length) {
                        continue;
                    }
                    if (!first) {
                        base.append('_');
                    }
                    base.append(tokens[i]);
                    first = false;
                }
                return new ColoredPath(dyeColors.get(c), base.toString());
            }
            return null;
        }

        private static int indexOfColor(String[] tokens, String[] parts) {
            outer : for (int i = 0; i + parts.length <= tokens.length; i++) {
                for (int j = 0; j < parts.length; j++) {
                    if (!tokens[i + j].equals(parts[j])) {
                        continue outer;
                    }
                }
                return i;
            }
            return -1;
        }
    }
    //endregion
}
