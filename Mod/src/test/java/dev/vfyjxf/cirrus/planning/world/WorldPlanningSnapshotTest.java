package dev.vfyjxf.cirrus.planning.world;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.storage.StorageSource;
import dev.vfyjxf.cirrus.api.recipe.storage.StorageSourceType;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.graph.purify.pass.ExoticAndPseudoDisplayPass;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Owned;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Provisionable;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Unbootstrappable;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.UnbootstrappableReason;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResourceCategory;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelDemandSpec;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.PlanningMode;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.impl.factory.Lists;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldPlanningSnapshotTest {

    private static ComponentStackKey item(String ns, String path) {
        return OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static MachineEntry machine(String ns, String path) {
        return OfflineContentTypes.machine(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static void addRecipe(
        RawRecipeGraph.Builder b,
        Namespace sys,
        ResourceLocation id,
        List<MachineEntry> machines,
        boolean hand,
        RecipeEvidenceTier tier,
        List<RawRecipeGraph.ConsumedInputSlot> inputs,
        List<RawRecipeGraph.ChannelSlot> channels,
        List<RawRecipeGraph.OutputSlot> outputs
    ) {
        b.addRecipe(
            sys,
            Optional.of(id),
            MachineCapabilityGroups.capabilityOf(sys),
            machines,
            hand,
            tier,
            1.0,
            Set.of(),
            inputs,
            channels,
            outputs,
            200L,
            400L,
            0L,
            false
        );
    }

    @Test
    void reusableChannelDemandSupportsSingleCraftAndFutureThroughputRateModes() {
        // 200 ticks = 10 seconds per craft, parallelism = 2.
        ChannelDemandSpec spec = new ChannelDemandSpec(1L, 200L, 2);

        // Single-craft mode needs 1 channel regardless of duration.
        assertEquals(1L, spec.requiredCount(PlanningMode.singleCraft));

        // 0.5 crafts/sec * 10s = 5.0 concurrent jobs -> ceil(5.0 / 2) = 3 parallel channels!
        assertEquals(3L, spec.requiredCount(new PlanningMode.TargetThroughputRate(0.5)));

        // StrategyConfig throughput extension wires cleanly into PlanningMode.
        StrategyConfig factoryCfg = StrategyConfig.builder()
                .throughputConfig(new StrategyConfig.ThroughputConfig(0.5, 2))
                .build();
        assertEquals(3L, spec.requiredCount(factoryCfg.planningMode()));
    }

    @Test
    void multiProfileStoreSwitchingAndJsonImportExportRoundTripWithTypedKeys() {
        ResourceLocation earlyId = ResourceLocation.fromNamespaceAndPath("modpack", "early_game");
        ResourceLocation lateId = ResourceLocation.fromNamespaceAndPath("modpack", "endgame_ae2");

        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey taggedTank = OfflineContentTypes.itemWithComponents(
            ResourceLocation.fromNamespaceAndPath("mekanism", "fluid_tank"),
            "{\"tier\":\"ultimate\"}"
        );
        ComponentStackKey hammer = item("immersiveengineering", "hammer");
        MachineEntry furnaceMachine = machine("minecraft", "furnace");
        MachineCapabilityId smelterCap = MachineCapabilityGroups.capabilityOf(Namespace.ofMc("smelting"));
        CompiledRecipeKey pinnedKey = new CompiledRecipeKey(
            Namespace.ofMc("smelting"),
            Optional.of(ResourceLocation.fromNamespaceAndPath("minecraft", "iron_ingot_from_smelting_raw_iron")),
            42L
        );
        TagKey<?> ingotTag = OfflineContentTypes.tagFor(
            OfflineContentTypes.itemContentType,
            ResourceLocation.fromNamespaceAndPath("c", "ingots/iron")
        );

        StrategyConfig customStrategy = StrategyConfig.builder()
                .allowBuildNewChannels(true)
                .materialWeight(1.5)
                .stepWeight(0.8)
                .closeCostRatioThreshold(0.12)
                .maxCutRounds(6)
                .softTimeLimitMs(350L)
                .allowExoticTransmutation(false)
                .throughputConfig(new StrategyConfig.ThroughputConfig(2.0, 4))
                .build();
        StrategyConfig.StrategyPreset customPreset = new StrategyConfig.StrategyPreset(
            ResourceLocation.fromNamespaceAndPath("modpack", "fast_factory"),
            "Fast Factory",
            customStrategy
        );

        WorldPlanningProfile early = WorldPlanningProfile.builder(earlyId)
                .displayName("Early Game")
                .promoteBaseSource(cobble)
                .promoteBaseSource(taggedTank)
                .ownMachineCapability(smelterCap, 2)
                .ownMachine(furnaceMachine, 2)
                .ownCatalyst(hammer, 1L)
                .pinRecipe(pinnedKey)
                .preferSystem(Namespace.ofMc("smelting"))
                .banSystem(Namespace.of("jei", "category/shops/buying"))
                .optInExoticSystem(Namespace.of("jei", "category/uu/matter"))
                .preferTagMember(ingotTag, item("minecraft", "iron_ingot"))
                .overridePurificationPass(ExoticAndPseudoDisplayPass.passId, true)
                .strategy(customStrategy)
                .saveStrategyPreset(customPreset)
                .build();

        WorldPlanningProfile late = WorldPlanningProfile.builder(lateId)
                .displayName("Endgame AE2")
                .strategy(StrategyConfig.builder().allowBuildNewChannels(false).build())
                .build();

        WorldPlanningProfileStore store = WorldPlanningProfileStore.createDetached();
        store.putProfile(early);
        store.putProfile(late);
        assertTrue(store.switchActiveProfile(earlyId));
        assertEquals(earlyId, store.activeProfileId());

        // Single-profile JSON round-trip.
        String singleJson = WorldPlanningProfileStore.exportProfileToJsonString(early).getOrThrow();
        WorldPlanningProfile decodedSingle = WorldPlanningProfileStore.parseProfileJsonString(singleJson).getOrThrow();
        assertEquals(early, decodedSingle);
        assertTrue(decodedSingle.promotedBaseSources().contains(taggedTank));
        assertEquals(1, decodedSingle.savedStrategyPresets().size());

        // Full multi-profile bundle JSON round-trip into a fresh store.
        String bundleJson = store.exportBundleToJsonString().getOrThrow();
        WorldPlanningProfileStore reimported = WorldPlanningProfileStore.createDetached();
        reimported.importBundleFromJsonString(bundleJson).getOrThrow();
        assertEquals(earlyId, reimported.activeProfileId());
        assertEquals(3, reimported.profiles().size()); // default + early + late
        assertEquals(early, reimported.findProfile(earlyId).orElseThrow());
        assertEquals(late, reimported.findProfile(lateId).orElseThrow());

        // Switch active profile within the same save.
        assertTrue(reimported.switchActiveProfile(lateId));
        assertFalse(reimported.activeProfile().strategy().allowBuildNewChannels());
    }

    @Test
    void storageSourceAdapterBuildsPlanningInventoryViewCleanly() {
        ComponentStackKey iron = item("minecraft", "iron_ingot");
        ComponentStackKey furnace = item("minecraft", "furnace");
        StorageSourceType<StorageSource> testType = new StorageSourceType<>(Namespace.of("test", "network"), null);
        StorageSource mockSource = new StorageSource() {
            @Override
            public StorageSourceType<?> type() {
                return testType;
            }

            @Override
            public Object identifier() {
                return "test-network";
            }

            @Override
            public RichIterable<? extends ContentVariant> contents() {
                return Lists.immutable.of(
                    OfflineContentTypes.stackOf(iron, 64L),
                    OfflineContentTypes.stackOf(furnace, 1L)
                );
            }
        };

        PlanningInventoryView inv = PlanningInventoryView.fromStorageSources(List.of(mockSource));
        assertEquals(64L, inv.exactAmount(iron));
        assertEquals(1L, inv.exactAmount(furnace));
        assertTrue(inv.hasExactOrBare(furnace, 1L));
    }

    @Test
    void stratifiedChannelUnlockFrontierHandlesMultiTierTreeInterlocksAndOverlays() {
        RawRecipeGraph.Builder b = RawRecipeGraph.builder(1L);
        Namespace crafting = Namespace.ofMc("crafting");
        Namespace smelting = Namespace.ofMc("smelting");
        Namespace crushing = Namespace.of("mod", "crushing");
        Namespace interlockA = Namespace.of("mod", "interlock_a");
        Namespace interlockB = Namespace.of("mod", "interlock_b");
        Namespace cobbleGenSys = Namespace.of("mod", "cobble_gen");

        ComponentStackKey cobble = item("minecraft", "cobblestone");
        ComponentStackKey cobble1x = item("compress", "cobble_1x");
        ComponentStackKey cobble2x = item("compress", "cobble_2x");
        ComponentStackKey rawIron = item("minecraft", "raw_iron");
        ComponentStackKey ironIngot = item("minecraft", "iron_ingot");
        ComponentStackKey ironDust = item("mod", "iron_dust");
        ComponentStackKey furnaceItem = item("minecraft", "furnace");
        ComponentStackKey crusherItem = item("mod", "crusher");
        ComponentStackKey machineA = item("mod", "machine_a");
        ComponentStackKey machineB = item("mod", "machine_b");
        ComponentStackKey fanItem = item("create", "encased_fan");
        ComponentStackKey fanWithNbt = OfflineContentTypes.itemWithComponents(
            ResourceLocation.fromNamespaceAndPath("create", "encased_fan"),
            "{\"speed\":32}"
        );
        ComponentStackKey washedOre = item("create", "washed_ore");
        ComponentStackKey genStone = item("mod", "gen_stone");

        List<MachineEntry> table = List.of(machine("minecraft", "crafting_table"));

        // Tier 1: craft furnace by hand (8 cobble -> furnace).
        addRecipe(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "craft_furnace"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, cobble, 8L)), List.of(), List.of(RawRecipeGraph.output(b, furnaceItem, 1L))
        );

        // Smelt iron in furnace (raw_iron -> iron_ingot).
        addRecipe(
            b, smelting, ResourceLocation.fromNamespaceAndPath("test", "smelt_iron"), List.of(machine("minecraft", "furnace")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, rawIron, 1L)), List.of(), List.of(RawRecipeGraph.output(b, ironIngot, 1L))
        );

        // Tier 2: craft crusher by hand using iron_ingot (requires furnace first -> Tier 2!).
        addRecipe(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "craft_crusher"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, ironIngot, 4L)), List.of(), List.of(RawRecipeGraph.output(b, crusherItem, 1L))
        );

        // Crush raw_iron in crusher -> 2 iron_dust.
        addRecipe(
            b, crushing, ResourceLocation.fromNamespaceAndPath("test", "crush_iron"), List.of(machine("mod", "crusher")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, rawIron, 1L)), List.of(), List.of(RawRecipeGraph.output(b, ironDust, 2L))
        );

        // Mutual interlock: machine_a requires interlock_b (machine_b), machine_b requires interlock_a (machine_a)!
        addRecipe(
            b, interlockB, ResourceLocation.fromNamespaceAndPath("test", "build_a_in_b"), List.of(machine("mod", "machine_b")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, cobble, 1L)), List.of(), List.of(RawRecipeGraph.output(b, machineA, 1L))
        );
        addRecipe(
            b, interlockA, ResourceLocation.fromNamespaceAndPath("test", "build_b_in_a"), List.of(machine("mod", "machine_a")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, cobble, 1L)), List.of(), List.of(RawRecipeGraph.output(b, machineB, 1L))
        );

        // Component-stripped machine fallback: washing uses bare create:encased_fan, player has encased_fan[nbt] in stock!
        Namespace washing = Namespace.of("create", "splashing");
        addRecipe(
            b, washing, ResourceLocation.fromNamespaceAndPath("test", "wash_ore"), List.of(machine("create", "encased_fan")), false, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, rawIron, 1L)), List.of(), List.of(RawRecipeGraph.output(b, washedOre, 1L))
        );

        // Packing chain: cobble <-> 1x <-> 2x (to verify multi-hop stock unpacking!).
        addRecipe(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "pack_1x"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, cobble, 9L)), List.of(), List.of(RawRecipeGraph.output(b, cobble1x, 1L))
        );
        addRecipe(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "unpack_1x"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, cobble1x, 1L)), List.of(), List.of(RawRecipeGraph.output(b, cobble, 9L))
        );
        addRecipe(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "pack_2x"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, cobble1x, 9L)), List.of(), List.of(RawRecipeGraph.output(b, cobble2x, 1L))
        );
        addRecipe(
            b, crafting, ResourceLocation.fromNamespaceAndPath("test", "unpack_2x"), table, true, RecipeEvidenceTier.tierA,
            List.of(RawRecipeGraph.singleInput(b, cobble2x, 1L)), List.of(), List.of(RawRecipeGraph.output(b, cobble1x, 9L))
        );

        // R6 zero-consumption generator producing gen_stone (must default to CRAFTABLE, NOT BASE_SOURCE!).
        addRecipe(
            b, cobbleGenSys, ResourceLocation.fromNamespaceAndPath("test", "gen_stone"), List.of(machine("minecraft", "furnace")), false, RecipeEvidenceTier.tierA,
            List.of(), List.of(), List.of(RawRecipeGraph.output(b, genStone, 1L))
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());

        // Inventory has encased_fan[nbt] and 2x compressed cobble!
        PlanningInventoryView inv = PlanningInventoryView.builder()
                .add(fanWithNbt, 1L)
                .add(cobble2x, 2L)
                .build();

        WorldPlanningProfile profile = WorldPlanningProfile.defaults();
        ResolvedWorldView world = ResolvedWorldView.resolve(purified, profile, inv);

        // 1. Multi-tier Channel Unlock Frontier:
        ChannelStatus smeltSt = world.channelStatus(new MachineChannelKey(MachineCapabilityGroups.capabilityOf(smelting))).orElseThrow();
        assertTrue(smeltSt instanceof Provisionable);
        Provisionable smeltProv = (Provisionable) smeltSt;
        assertEquals(1, smeltProv.bootstrapTier());
        assertTrue(smeltProv.prerequisiteChannels().isEmpty());

        ChannelStatus crushSt = world.channelStatus(new MachineChannelKey(MachineCapabilityGroups.capabilityOf(crushing))).orElseThrow();
        assertTrue(crushSt instanceof Provisionable);
        Provisionable crushProv = (Provisionable) crushSt;
        assertEquals(2, crushProv.bootstrapTier());
        assertTrue(crushProv.prerequisiteChannels().contains(new MachineChannelKey(MachineCapabilityGroups.capabilityOf(smelting))));
        assertEquals(ResourceCategory.craftable, world.resourceStatus(ironDust).orElseThrow().category());

        // 2. Component-stripped machine ownership matching: encased_fan[nbt] in inventory owns create:splashing!
        ChannelStatus washSt = world.channelStatus(new MachineChannelKey(MachineCapabilityGroups.capabilityOf(washing))).orElseThrow();
        assertTrue(washSt instanceof Owned);
        Owned washOwned = (Owned) washSt;
        assertTrue(washOwned.inferredFromInventory());

        // 3. Mutual interlock M_A <-> M_B caught cleanly as SELF_OR_MUTUAL_INTERLOCK!
        ChannelStatus lockA = world.channelStatus(new MachineChannelKey(MachineCapabilityGroups.capabilityOf(interlockA))).orElseThrow();
        assertTrue(lockA instanceof Unbootstrappable);
        Unbootstrappable unbootA = (Unbootstrappable) lockA;
        assertEquals(UnbootstrappableReason.selfOrMutualInterlock, unbootA.reason());
        assertFalse(unbootA.blockingChannels().isEmpty());

        // 4. R6 zero-consumption generator defaults to CRAFTABLE (NOT BASE_SOURCE), becomes BASE_SOURCE when promoted!
        var genStatus = world.resourceStatus(genStone).orElseThrow();
        assertTrue(genStatus.candidateBaseGenerator());
        assertFalse(genStatus.baseSource());
        assertEquals(ResourceCategory.craftable, genStatus.category());

        WorldPlanningProfile promotedProfile = profile.toBuilder().promoteBaseSource(genStone).build();
        ResolvedWorldView promotedWorld = ResolvedWorldView.resolve(purified, promotedProfile, inv);
        assertTrue(promotedWorld.resourceStatus(genStone).orElseThrow().baseSource());
        assertEquals(ResourceCategory.baseSource, promotedWorld.resourceStatus(genStone).orElseThrow().category());

        // 5. Multi-hop stock-anchored unpacking activated for 2x -> 1x -> cobble!
        assertFalse(world.activeStockUnpackProducersOf(purified.resourceIdOf(cobble1x)).isEmpty());
        assertFalse(world.activeStockUnpackProducersOf(purified.resourceIdOf(cobble)).isEmpty());

        // 6. allowBuildNewChannels == false marks unowned furnace/crusher as BUILDING_DISALLOWED!
        StrategyConfig noBuild = StrategyConfig.builder().allowBuildNewChannels(false).build();
        ResolvedWorldView lockedWorld = ResolvedWorldView.resolve(purified, profile, inv, noBuild);
        ChannelStatus lockedSmelt = lockedWorld.channelStatus(new MachineChannelKey(MachineCapabilityGroups.capabilityOf(smelting))).orElseThrow();
        assertTrue(lockedSmelt instanceof Unbootstrappable);
        Unbootstrappable disallowed = (Unbootstrappable) lockedSmelt;
        assertEquals(UnbootstrappableReason.buildingDisallowed, disallowed.reason());
        assertEquals(ResourceCategory.unreachable, lockedWorld.resourceStatus(ironDust).orElseThrow().category());
    }
}
