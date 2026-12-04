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
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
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

    /**
     * Fast allocation-light tag classification returning {@link EnumSet} directly using a
     * per-normalization {@link LexicalCache}. Semantics are 100% identical to
     * {@code EnumSet.copyOf(tagSet(classify(record, mirrorDuplicate, suspectJei, hasReversePackingPartner)))}.
     */
    static EnumSet<CanonicalRecipeTag> classifyTags(
        RawRecipeRecord record,
        boolean mirrorDuplicate,
        boolean suspectJei,
        boolean hasReversePackingPartner,
        LexicalCache cache
    ) {
        EnumSet<CanonicalRecipeTag> tags = EnumSet.noneOf(CanonicalRecipeTag.class);
        Set<Namespace> sysTags = record.systemTags();

        if (mirrorDuplicate
                || sysTags.contains(RecipeSystemTags.displayOnly)
                || sysTags.contains(RecipeSystemTags.mirrorDuplicate)
                || isDebugOrUnobtainableRecipe(record, cache)) {
            tags.add(CanonicalRecipeTag.junkOrDuplicate);
        }

        if (suspectJei) {
            tags.add(CanonicalRecipeTag.suspiciousJei);
        }

        if (sysTags.contains(RecipeSystemTags.resourceGen)) {
            tags.add(CanonicalRecipeTag.resourceGeneration);
        }

        List<RawOutputSlot> outputs = record.outputs();
        int outSize = outputs.size();
        ComponentStackKey singleOutKey = outSize == 1 ? outputs.get(0).resource() : null;
        Set<ComponentStackKey> outKeys = null;
        if (outSize > 1) {
            outKeys = new HashSet<>(outSize * 2);
            for (int i = 0; i < outSize; i++) {
                outKeys.add(outputs.get(i).resource());
            }
        }

        boolean hasConsumed = false;
        boolean catalyticOverlap = false;
        boolean variantExchange = false;
        List<RawIngredientSlot> inputs = record.inputs();
        for (int i = 0; i < inputs.size(); i++) {
            RawIngredientSlot in = inputs.get(i);
            if (!in.catalyst()) {
                hasConsumed = true;
                List<ComponentStackKey> cands = in.candidates();
                int csz = cands.size();
                if (csz == 1) {
                    ComponentStackKey only = cands.get(0);
                    if (singleOutKey != null ? singleOutKey.equals(only) : (outKeys != null && outKeys.contains(only))) {
                        catalyticOverlap = true;
                    }
                } else if (csz > 1 && !variantExchange) {
                    if (singleOutKey != null) {
                        if (cache.listContains(cands, singleOutKey)) {
                            variantExchange = true;
                        }
                    } else if (outKeys != null) {
                        for (int j = 0; j < csz; j++) {
                            if (outKeys.contains(cands.get(j))) {
                                variantExchange = true;
                                break;
                            }
                        }
                    }
                }
            }
        }
        if (catalyticOverlap) {
            tags.add(CanonicalRecipeTag.catalyticLoop);
        } else if (!hasConsumed && outSize > 0) {
            tags.add(CanonicalRecipeTag.resourceGeneration);
        }
        if (variantExchange) {
            tags.add(CanonicalRecipeTag.variantSwap);
        }

        if (hasConsumed && isRecolorRecipe(record, cache)) {
            tags.add(CanonicalRecipeTag.recolor);
        }

        if (hasConsumed && isRecyclingRecipe(record, cache)) {
            tags.add(CanonicalRecipeTag.recycling);
        }

        if (hasReversePackingPartner && inputs.size() == 1 && outSize == 1) {
            RawIngredientSlot in = inputs.get(0);
            RawOutputSlot o = outputs.get(0);
            if (!in.catalyst()
                    && in.candidates().size() == 1
                    && !in.candidates().get(0).equals(o.resource())) {
                long a = in.amount();
                long b = o.amount();
                if ((a == 9L && b == 1L) || (a == 1L && b == 9L) || (a == 4L && b == 1L) || (a == 1L && b == 4L)) {
                    tags.add(CanonicalRecipeTag.packingUnpacking);
                }
            }
        }

        for (CanonicalRecipeTag existing : record.canonicalTags()) {
            tags.add(existing);
        }

        if (tags.isEmpty() || (tags.size() == 1 && tags.contains(CanonicalRecipeTag.resourceGeneration))) {
            tags.add(CanonicalRecipeTag.normalProduction);
        }
        return tags;
    }

    //region lexical structural helpers

    private static boolean isRecolorRecipe(RawRecipeRecord record) {
        return isRecolorRecipe(record, null);
    }

    private static boolean isRecolorRecipe(RawRecipeRecord record, @Nullable LexicalCache cache) {
        for (RawOutputSlot output : record.outputs()) {
            ColoredPath outPath = cache != null
                    ? cache.coloredPath(output.resource().location())
                    : ColoredPath.parse(output.resource().location());
            if (outPath == null) {
                continue;
            }
            for (RawIngredientSlot input : record.inputs()) {
                if (input.catalyst()) {
                    continue;
                }
                List<ComponentStackKey> cands = input.candidates();
                if (cache != null && cands.size() > 1) {
                    if (cache.listHasDifferentColorForBase(cands, outPath.base(), outPath.color())) {
                        return true;
                    }
                    continue;
                }
                for (ComponentStackKey candidate : cands) {
                    ColoredPath inPath = cache != null
                            ? cache.coloredPath(candidate.location())
                            : ColoredPath.parse(candidate.location());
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
        return isRecyclingRecipe(record, null);
    }

    private static boolean isRecyclingRecipe(RawRecipeRecord record, @Nullable LexicalCache cache) {
        for (RawOutputSlot output : record.outputs()) {
            String material = cache != null
                    ? cache.baseMaterial(output.resource().location())
                    : baseMaterialOf(output.resource().location());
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
        return isDebugOrUnobtainableRecipe(record, null);
    }

    private static boolean isDebugOrUnobtainableRecipe(RawRecipeRecord record, @Nullable LexicalCache cache) {
        if (record.explicitId().isPresent()) {
            ResourceLocation id = record.explicitId().get();
            if (cache != null ? cache.isDebug(id) : hasStrictDebugMarker(id)) {
                return true;
            }
        }
        for (RawOutputSlot output : record.outputs()) {
            ResourceLocation loc = output.resource().location();
            if (cache != null ? cache.isDebug(loc) : hasStrictDebugMarker(loc)) {
                return true;
            }
        }
        for (RawIngredientSlot input : record.inputs()) {
            List<ComponentStackKey> cands = input.candidates();
            if (cands.isEmpty()) {
                continue;
            }
            boolean allCandidatesDebug = true;
            for (ComponentStackKey candidate : cands) {
                ResourceLocation loc = candidate.location();
                if (!(cache != null ? cache.isDebug(loc) : hasStrictDebugMarker(loc))) {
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
            String path = loc.getPath();
            int len = path.length();
            if (len == 0) {
                return null;
            }
            // Fast zero-regex scan for '_' delimited tokens without String.split.
            int tokenCount = 1;
            for (int i = 0; i < len; i++) {
                if (path.charAt(i) == '_') {
                    tokenCount++;
                }
            }
            int[] starts = new int[tokenCount];
            int[] ends = new int[tokenCount];
            int t = 0;
            int s = 0;
            boolean maybeColored = false;
            for (int i = 0; i <= len; i++) {
                if (i == len || path.charAt(i) == '_') {
                    starts[t] = s;
                    ends[t] = i;
                    if (!maybeColored && isColorWord(path, s, i)) {
                        maybeColored = true;
                    }
                    t++;
                    s = i + 1;
                }
            }
            if (!maybeColored) {
                return null;
            }
            // Match trailing empty-token stripping behavior of String.split("_")
            int effectiveCount = tokenCount;
            while (effectiveCount > 0 && starts[effectiveCount - 1] == ends[effectiveCount - 1]) {
                effectiveCount--;
            }
            for (int c = 0; c < dyeColors.size(); c++) {
                String[] parts = dyeColorTokens.get(c);
                int at = indexOfColor(path, starts, ends, effectiveCount, parts);
                if (at < 0) {
                    continue;
                }
                StringBuilder base = new StringBuilder(loc.getNamespace().length() + 1 + len)
                        .append(loc.getNamespace())
                        .append(':');
                boolean first = true;
                for (int i = 0; i < effectiveCount; i++) {
                    if (i >= at && i < at + parts.length) {
                        continue;
                    }
                    if (!first) {
                        base.append('_');
                    }
                    base.append(path, starts[i], ends[i]);
                    first = false;
                }
                return new ColoredPath(dyeColors.get(c), base.toString());
            }
            return null;
        }

        private static boolean isColorWord(String path, int start, int end) {
            int tokLen = end - start;
            if (tokLen < 3 || tokLen > 7) {
                return false;
            }
            for (String w : dyeColorWords) {
                if (w.length() == tokLen && path.regionMatches(start, w, 0, tokLen)) {
                    return true;
                }
            }
            return false;
        }

        private static int indexOfColor(String path, int[] starts, int[] ends, int tokenCount, String[] parts) {
            outer : for (int i = 0; i + parts.length <= tokenCount; i++) {
                for (int j = 0; j < parts.length; j++) {
                    String p = parts[j];
                    int s = starts[i + j];
                    if (ends[i + j] - s != p.length() || !path.regionMatches(s, p, 0, p.length())) {
                        continue outer;
                    }
                }
                return i;
            }
            return -1;
        }
    }

    static final class LexicalCache {
        private static final ColoredPath noColor = new ColoredPath("", "");
        private static final String noMaterial = "";
        private static final String multiColor = "*";
        private static final Object seenOnce = new Object();

        private final Map<ResourceLocation, ColoredPath> colorByLoc = new HashMap<>(4096);
        private final Map<ResourceLocation, String> materialByLoc = new HashMap<>(4096);
        private final Map<ResourceLocation, Boolean> debugByLoc = new HashMap<>(4096);
        private final IdentityHashMap<List<ComponentStackKey>, Object> listColorBases = new IdentityHashMap<>(512);
        private final IdentityHashMap<List<ComponentStackKey>, Object> listMembershipSets = new IdentityHashMap<>(512);

        @Nullable
        ColoredPath coloredPath(@Nullable ResourceLocation loc) {
            if (loc == null) {
                return null;
            }
            ColoredPath cached = colorByLoc.get(loc);
            if (cached != null) {
                return cached == noColor ? null : cached;
            }
            ColoredPath parsed = ColoredPath.parse(loc);
            colorByLoc.put(loc, parsed == null ? noColor : parsed);
            return parsed;
        }

        @Nullable
        String baseMaterial(@Nullable ResourceLocation loc) {
            if (loc == null) {
                return null;
            }
            String cached = materialByLoc.get(loc);
            if (cached != null) {
                return cached.isEmpty() ? null : cached;
            }
            String mat = baseMaterialOf(loc);
            materialByLoc.put(loc, mat == null ? noMaterial : mat);
            return mat;
        }

        boolean isDebug(@Nullable ResourceLocation loc) {
            if (loc == null) {
                return false;
            }
            Boolean cached = debugByLoc.get(loc);
            if (cached != null) {
                return cached;
            }
            boolean d = hasStrictDebugMarker(loc);
            debugByLoc.put(loc, d);
            return d;
        }

        @SuppressWarnings("unchecked")
        boolean listContains(List<ComponentStackKey> list, ComponentStackKey key) {
            int sz = list.size();
            if (sz <= 16) {
                for (int i = 0; i < sz; i++) {
                    if (list.get(i).equals(key)) {
                        return true;
                    }
                }
                return false;
            }
            Object entry = listMembershipSets.get(list);
            if (entry == null) {
                // First encounter of this list instance: zero-allocation linear scan.
                // Promote to a HashSet only if the same shared list instance is queried again.
                listMembershipSets.put(list, seenOnce);
                for (int i = 0; i < sz; i++) {
                    if (list.get(i).equals(key)) {
                        return true;
                    }
                }
                return false;
            }
            Set<ComponentStackKey> set;
            if (entry == seenOnce) {
                set = new HashSet<>((int) (sz / 0.75f) + 1);
                set.addAll(list);
                listMembershipSets.put(list, set);
            } else {
                set = (Set<ComponentStackKey>) entry;
            }
            return set.contains(key);
        }

        @SuppressWarnings("unchecked")
        boolean listHasDifferentColorForBase(List<ComponentStackKey> list, String base, String outColor) {
            Object entry = listColorBases.get(list);
            if (entry == null) {
                // First encounter: scan linearly using cached coloredPath() with zero Map allocation.
                listColorBases.put(list, seenOnce);
                for (int i = 0; i < list.size(); i++) {
                    ColoredPath cp = coloredPath(list.get(i).location());
                    if (cp != null && !cp.color().equals(outColor) && cp.base().equals(base)) {
                        return true;
                    }
                }
                return false;
            }
            Map<String, String> byBase;
            if (entry == seenOnce) {
                Map<String, String> built = null;
                for (int i = 0; i < list.size(); i++) {
                    ColoredPath cp = coloredPath(list.get(i).location());
                    if (cp == null) {
                        continue;
                    }
                    if (built == null) {
                        built = new HashMap<>(8);
                    }
                    String prev = built.get(cp.base());
                    if (prev == null) {
                        built.put(cp.base(), cp.color());
                    } else if (!prev.equals(multiColor) && !prev.equals(cp.color())) {
                        built.put(cp.base(), multiColor);
                    }
                }
                byBase = built == null ? Collections.emptyMap() : built;
                listColorBases.put(list, byBase);
            } else {
                byBase = (Map<String, String>) entry;
            }
            String color = byBase.get(base);
            if (color == null) {
                return false;
            }
            return color.equals(multiColor) || !color.equals(outColor);
        }
    }
    //endregion
}
