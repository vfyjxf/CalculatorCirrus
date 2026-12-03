package dev.vfyjxf.cirrus.api.recipe;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FluidContainerContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ChanceNormalizationMode;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.HeuristicCandidate;
import dev.vfyjxf.cirrus.api.recipe.projection.PoweredToolMode;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.projection.context.CalculatorProjectionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionPipeline;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end dev runtime verification of {@code cirrus_test:proj_*} showcase items, NeoForge
 * {@link Capabilities.EnergyStorage#ITEM} capabilities, {@code cirrus_test:proj_workshop} recipes,
 * and the real registered {@link RecipeApi#defaultProjectionPipeline()}.
 */
@ExtendWith(EphemeralTestServerProvider.class)
public class ProjectionShowcaseDevTest {

    private static final String testModId = "cirrus_test";
    private static final Namespace workshopSystemId = Namespace.of(testModId, "proj_workshop");

    private static final List<String> allShowcaseItems = List.of(
        "proj_iron_hammer",
        "proj_electric_hammer",
        "proj_laser_cutter",
        "proj_unbreakable_saw",
        "proj_repairable_blade",
        "proj_upgraded_blade",
        "proj_workbench_machine",
        "proj_catalyst_mold",
        "proj_raw_alloy",
        "proj_repair_kit",
        "proj_upgrade_core",
        "proj_metal_plate",
        "proj_metal_foil",
        "proj_metal_wire",
        "proj_silicon_wafer",
        "proj_optical_lens",
        "proj_pure_crystal",
        "proj_rare_dust",
        "proj_trace_gem"
    );

    @Test
    void showcaseItemsAndCapabilitiesAreRegisteredInDev(MinecraftServer server) throws Exception {
        ClassLoader cl = ProjectionShowcaseDevTest.class.getClassLoader();
        JsonObject langJson;
        try (InputStream in = cl.getResourceAsStream("assets/" + testModId + "/lang/en_us.json")) {
            assertNotNull(in, "cirrus_test en_us.json missing from dev classpath");
            langJson = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
        assertTrue(langJson.has("cirrus.system." + testModId + ".proj_workshop"));

        try (InputStream modLangIn = cl.getResourceAsStream("assets/calculator_cirrus/lang/en_us.json")) {
            assertNotNull(modLangIn, "calculator_cirrus en_us.json missing from classpath");
            JsonObject modLang = JsonParser.parseReader(new InputStreamReader(modLangIn, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            assertEquals("Off", modLang.get("cirrus.ui.projection.opt.chance_mode.off").getAsString());
            assertEquals("Off", modLang.get("cirrus.ui.workbench.database.sources_filter_disabled").getAsString());
            assertEquals("On", modLang.get("cirrus.ui.workbench.database.sources_filter_enabled").getAsString());
        }

        for (String name : allShowcaseItems) {
            Item item = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath(testModId, name));
            assertNotEquals(Items.AIR, item, "Showcase item not registered: " + name);
            assertTrue(langJson.has("item." + testModId + "." + name), "Missing en_us lang key for " + name);
            try (InputStream modelIn = cl.getResourceAsStream("assets/" + testModId + "/models/item/" + name + ".json")) {
                assertNotNull(modelIn, "Missing item model JSON for " + name);
                JsonObject model = JsonParser.parseReader(new InputStreamReader(modelIn, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                assertTrue(model.has("parent") && model.has("textures"), "Invalid item model JSON for " + name);
            }
        }

        // 1. Iron hammer: 64 durability + self-remainder returning damaged self
        ItemStack ironHammer = new ItemStack(showcaseItem("proj_iron_hammer"));
        assertTrue(ironHammer.isDamageableItem());
        assertEquals(64, ironHammer.getMaxDamage());
        assertTrue(ironHammer.hasCraftingRemainingItem());
        ItemStack remainder = ironHammer.getCraftingRemainingItem();
        assertEquals(ironHammer.getItem(), remainder.getItem());
        assertEquals(1, remainder.getDamageValue());

        // 2. Electric hammer: BOTH 64 durability AND real NeoForge IEnergyStorage(32,000 FE)
        ItemStack electricHammer = new ItemStack(showcaseItem("proj_electric_hammer"));
        assertTrue(electricHammer.isDamageableItem());
        assertEquals(64, electricHammer.getMaxDamage());
        IEnergyStorage hammerEnergy = electricHammer.getCapability(Capabilities.EnergyStorage.ITEM);
        assertNotNull(hammerEnergy);
        assertEquals(32_000, hammerEnergy.getMaxEnergyStored());
        assertEquals(32_000, hammerEnergy.getEnergyStored());

        // 3. Laser cutter: pure electric (non-damageable) + real IEnergyStorage(50,000 FE)
        ItemStack laserCutter = new ItemStack(showcaseItem("proj_laser_cutter"));
        assertFalse(laserCutter.isDamageableItem());
        IEnergyStorage laserEnergy = laserCutter.getCapability(Capabilities.EnergyStorage.ITEM);
        assertNotNull(laserEnergy);
        assertEquals(50_000, laserEnergy.getMaxEnergyStored());

        // 4. Unbreakable saw: carries DataComponents.UNBREAKABLE
        ItemStack unbreakableSaw = new ItemStack(showcaseItem("proj_unbreakable_saw"));
        assertTrue(unbreakableSaw.has(DataComponents.UNBREAKABLE));
    }

    @Test
    void liveProjectionPipelineHandlesEveryShowcaseRecipeInDev(MinecraftServer server) {
        RecipeApi api = RecipeApi.instance();
        RecipeSystem<?> system = api.findSystem(workshopSystemId);
        assertNotNull(system, "cirrus_test:proj_workshop system must be registered");
        assertEquals(14, system.allRecipes().size());

        ProjectionPipeline livePipeline = api.defaultProjectionPipeline();
        ResolveContext resolveCtx = ResolveContext.empty();

        // 1. Durability tool
        ProjectionResult durRes = livePipeline.trace(
            new ExecutionContext(),
            resolveShowcase(system, resolveCtx, "durability_plate_press")
        );
        var durSlot = durRes.projected().slot(SlotAddress.input(0));
        assertNotNull(durSlot);
        assertTrue(durSlot.content() instanceof DurabilityContent);
        assertEquals(2, ((DurabilityContent) durSlot.content()).durabilityCost());
        assertEquals(32L, ((DurabilityContent) durSlot.content()).usesPerTool());

        // 2. Electric variant of durability tool (auto-converted via real IEnergyStorage: 2 dur * 200 FE/dur = 400 FE!)
        RecipeProjection variantRaw = resolveShowcase(system, resolveCtx, "electric_variant_plate_press");
        ProjectionResult variantChargeRes = livePipeline.trace(new ExecutionContext(), variantRaw);
        var variantSlot = variantChargeRes.projected().slot(SlotAddress.input(0));
        assertNotNull(variantSlot);
        assertTrue(variantSlot.content() instanceof EnergyToolContent);
        EnergyToolContent variantEnergy = (EnergyToolContent) variantSlot.content();
        assertEquals(400L, variantEnergy.energyCost());
        assertEquals(32_000L, variantEnergy.maxCapacity());
        assertEquals(80L, variantEnergy.usesPerTool());

        ProjectionResult variantUnpackRes = livePipeline.trace(
            new ExecutionContext().set(ProjectionKeys.poweredToolMode, PoweredToolMode.unpackToEnergy),
            variantRaw
        );
        var unpackedTool = variantUnpackRes.projected().slot(SlotAddress.input(0));
        assertNotNull(unpackedTool);
        assertTrue(((InputContent) unpackedTool.content()).notConsumed());
        ProjectionSlot<InputContent> unpackedFe = variantUnpackRes.projected().inputs().detect(
            s -> s.content() instanceof ValueContent<?> val && val.type() == CirrusTypes.Contents.energy
        );
        assertNotNull(unpackedFe);
        assertEquals(400L, unpackedFe.amount());

        // 3. Pure electric tool
        ProjectionResult pureFeRes = livePipeline.trace(
            new ExecutionContext(),
            resolveShowcase(system, resolveCtx, "pure_electric_wafer_cut")
        );
        var laserSlot = pureFeRes.projected().slot(SlotAddress.input(0));
        assertNotNull(laserSlot);
        assertTrue(laserSlot.content() instanceof EnergyToolContent);
        assertEquals(500L, ((EnergyToolContent) laserSlot.content()).energyCost());
        assertEquals(50_000L, ((EnergyToolContent) laserSlot.content()).maxCapacity());

        // 4. Unbreakable saw -> catalyst
        ProjectionResult unbreakableRes = livePipeline.trace(
            new ExecutionContext(),
            resolveShowcase(system, resolveCtx, "unbreakable_saw_cut")
        );
        var sawSlot = unbreakableRes.projected().slot(SlotAddress.input(0));
        assertNotNull(sawSlot);
        assertTrue(((InputContent) sawSlot.content()).notConsumed());

        // 5. Blade repair with worn blade (maxDamage=250 -> 25% = 62 per kit -> 125 damage needs ceil(125/62) = 3 kits)
        ItemStack wornBlade = new ItemStack(showcaseItem("proj_repairable_blade"));
        wornBlade.setDamageValue(125);
        wornBlade.set(DataComponents.CUSTOM_NAME, Component.literal("Dev Blade"));
        ProjectionResult repairRes = livePipeline.trace(
            new ExecutionContext()
                    .set(ProjectionKeys.upgradeSourceStack, wornBlade)
                    .set(ProjectionKeys.repairAutoScaleMaterial, true),
            resolveShowcase(system, resolveCtx, "blade_repair")
        );
        assertEquals(3L, Objects.requireNonNull(repairRes.projected().slot(SlotAddress.input(1))).amount());
        ItemStack repairedOut = extractItem(Objects.requireNonNull(repairRes.projected().slot(SlotAddress.output(0))));
        assertEquals(0, repairedOut.getDamageValue());
        assertEquals(Component.literal("Dev Blade"), repairedOut.get(DataComponents.CUSTOM_NAME));
        assertTrue(
            repairRes.projected().attribute(ProjectionKeys.heuristicCandidates) == null,
            "Already-annotated toolRepair recipe must not emit redundant heuristic candidates"
        );

        // 6. Blade upgrade with partial component inheritance
        ProjectionResult upgradeRes = livePipeline.trace(
            new ExecutionContext().set(ProjectionKeys.upgradeSourceStack, wornBlade),
            resolveShowcase(system, resolveCtx, "blade_upgrade")
        );
        ItemStack upgradedOut = extractItem(Objects.requireNonNull(upgradeRes.projected().slot(SlotAddress.output(0))));
        assertEquals(Component.literal("Dev Blade"), upgradedOut.get(DataComponents.CUSTOM_NAME));
        assertEquals(250, upgradedOut.getDamageValue());
        assertEquals(Integer.valueOf(1), upgradedOut.get(DataComponents.REPAIR_COST));
        assertTrue(
            upgradeRes.projected().attribute(ProjectionKeys.heuristicCandidates) == null,
            "Already-annotated upgrade recipe must not emit redundant heuristic candidates"
        );
        // Verify DisplayModel meta rows have compact badges and clean human-readable summaries (no raw paths/records)
        var upgradeModel = upgradeRes.toDisplayModel();
        assertFalse(upgradeModel.metaChangeRows().isEmpty());
        for (var metaRow : upgradeModel.metaChangeRows()) {
            assertTrue(metaRow.badge().length() <= 6, "Meta badge must stay compact, got: " + metaRow.badge());
            String summary = metaRow.metaSummary() == null ? "" : metaRow.metaSummary();
            assertFalse(summary.contains("projection/tag/"), "Raw tag path leaked: " + summary);
            assertFalse(summary.contains("Indexed["), "Raw SlotAddress leaked: " + summary);
            assertFalse(summary.contains("HeuristicCandidate["), "Raw HeuristicCandidate leaked: " + summary);
        }

        // 7. Fluid container return fold + HIGH heuristic discovery
        RecipeProjection washRaw = resolveShowcase(system, resolveCtx, "fluid_crystal_wash");
        List<HeuristicCandidate> washHints = livePipeline.trace(new ExecutionContext(), washRaw)
                .projected().attribute(ProjectionKeys.heuristicCandidates);
        assertNotNull(washHints);
        assertTrue(
            washHints.stream().anyMatch(
                c -> c.kind() == HeuristicCandidate.Kind.fluidContainer
                        && c.confidence() == HeuristicCandidate.Confidence.high
            )
        );
        ProjectionResult foldedWash = livePipeline.trace(
            new ExecutionContext().set(ProjectionKeys.autoFoldFluidContainers, true),
            washRaw
        );
        assertEquals(1, foldedWash.projected().outputs().size());
        assertNotNull(foldedWash.projected().inputs().detect(s -> s.content() instanceof FluidContainerContent));

        // 8. Probabilistic sieve: heuristic + bulk average mode
        RecipeProjection sieveRaw = resolveShowcase(system, resolveCtx, "probabilistic_ore_sieve");
        List<HeuristicCandidate> sieveHints = livePipeline.trace(new ExecutionContext(), sieveRaw)
                .projected().attribute(ProjectionKeys.heuristicCandidates);
        assertNotNull(sieveHints);
        assertTrue(sieveHints.stream().anyMatch(c -> c.kind() == HeuristicCandidate.Kind.chanceNormalization));

        ProjectionResult avgSieve = livePipeline.trace(
            new ExecutionContext()
                    .set(ProjectionKeys.chanceNormalizationMode, ChanceNormalizationMode.average)
                    .set(ProjectionContextKeys.calculator, new CalculatorProjectionContext(null, 64, 1L)),
            sieveRaw
        );
        assertTrue(avgSieve.runnable());
        // 100% plate + 25% dust kept and scaled by 4x; 2% rare gem stripped (< 5% cutoff)
        assertEquals(2, avgSieve.projected().outputs().size());

        // 9. Overclock + parallel scaling
        ProjectionResult ocRes = livePipeline.trace(
            new ExecutionContext()
                    .set(ProjectionKeys.speedMultiplierPercent, 200L)
                    .set(ProjectionKeys.energyMultiplierPercent, 200L)
                    .set(ProjectionKeys.parallelBatchCount, 4L),
            resolveShowcase(system, resolveCtx, "overclock_alloy_press")
        );
        assertEquals(16_000L, Objects.requireNonNull(ocRes.projected().slot(SlotAddress.input(2))).amount());
        assertEquals(40L, Objects.requireNonNull(ocRes.projected().slot(SlotAddress.input(3))).amount());
        assertEquals(8L, Objects.requireNonNull(ocRes.projected().slot(SlotAddress.output(0))).amount());

        // 10-14. Unannotated heuristic showcase recipes
        assertHasCandidate(livePipeline, system, resolveCtx, "heuristic_self_remainder_foil", HeuristicCandidate.Kind.durabilityTool, HeuristicCandidate.Confidence.high);
        assertHasCandidate(livePipeline, system, resolveCtx, "heuristic_electric_variant_wire", HeuristicCandidate.Kind.poweredTool, HeuristicCandidate.Confidence.high);
        assertHasCandidate(livePipeline, system, resolveCtx, "heuristic_pure_electric_lens", HeuristicCandidate.Kind.poweredTool, HeuristicCandidate.Confidence.medium);
        assertHasCandidate(livePipeline, system, resolveCtx, "heuristic_blade_repair", HeuristicCandidate.Kind.toolRepair, HeuristicCandidate.Confidence.medium);
        assertHasCandidate(livePipeline, system, resolveCtx, "heuristic_blade_upgrade", HeuristicCandidate.Kind.componentInheritance, HeuristicCandidate.Confidence.medium);

        // Verify autoApplyHighConfidenceHeuristics auto-promotes unannotated self-remainder electric variant!
        ProjectionResult autoElectricRes = livePipeline.trace(
            new ExecutionContext().set(ProjectionKeys.autoApplyHighConfidenceHeuristics, true),
            resolveShowcase(system, resolveCtx, "heuristic_electric_variant_wire")
        );
        var autoElectricSlot = autoElectricRes.projected().slot(SlotAddress.input(0));
        assertNotNull(autoElectricSlot);
        assertTrue(autoElectricSlot.content() instanceof EnergyToolContent);
        assertEquals(200L, ((EnergyToolContent) autoElectricSlot.content()).energyCost());
        assertEquals(32_000L, ((EnergyToolContent) autoElectricSlot.content()).maxCapacity());
    }

    private static void assertHasCandidate(
        ProjectionPipeline pipeline,
        RecipeSystem<?> system,
        ResolveContext resolveCtx,
        String recipeName,
        HeuristicCandidate.Kind kind,
        HeuristicCandidate.Confidence confidence
    ) {
        List<HeuristicCandidate> hints = pipeline.trace(
            new ExecutionContext(),
            resolveShowcase(system, resolveCtx, recipeName)
        ).projected().attribute(ProjectionKeys.heuristicCandidates);
        assertNotNull(hints, "Expected heuristic candidates for " + recipeName);
        assertTrue(
            hints.stream().anyMatch(c -> c.kind() == kind && c.confidence() == confidence),
            "Expected " + confidence + " " + kind + " candidate for " + recipeName + ", got: " + hints
        );
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static RecipeProjection resolveShowcase(
        RecipeSystem system,
        ResolveContext context,
        String recipeName
    ) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(testModId, "proj_workshop/" + recipeName);
        Object recipe = system.findRecipe(id);
        assertNotNull(recipe, "Showcase recipe not found: " + id);
        ResolveResult resolved = system.resolveFallback(context, recipe);
        assertTrue(resolved.resolved(), "Failed to resolve showcase recipe: " + id);
        return Objects.requireNonNull(resolved.projection());
    }

    private static Item showcaseItem(String name) {
        return BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath(testModId, name));
    }

    private static ItemStack extractItem(ProjectionSlot<?> slot) {
        assertTrue(slot.content() instanceof StackContent<?, ?>);
        return ((StackContent<?, ?>) slot.content()).<Item, ItemStack>cast().content().value();
    }
}
