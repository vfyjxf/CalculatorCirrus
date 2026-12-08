package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.BaseContract;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.WorldKnowledgeSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.spi.BaseBoundaryProvider;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Externalized Minecraft/modpack domain defaults (living in bridge layer, not in pure core).
 * Declares:
 * - Protected high-value / rare items forbidden from automatic gathering (diamond, emerald, ancient_debris, etc.)
 * - Certified common surface natural leaves (oak_log, cobblestone, sand, gravel, clay_ball, etc.)
 * - Default Base boundary contracts with calibrated non-zero relative prices & partial orderings.
 */
public final class DefaultDomainProfileProvider implements BaseBoundaryProvider {

    public static final DefaultDomainProfileProvider instance = new DefaultDomainProfileProvider();

    private static volatile @Nullable BaseBoundarySnapshot cachedDefaultSnapshot;
    private static volatile @Nullable WorldKnowledgeSnapshot cachedDefaultWorldKnowledge;

    private DefaultDomainProfileProvider() {}

    @Override
    public String providerId() {
        return "cirrus:default_domain_profile";
    }

    @Override
    public BaseBoundarySnapshot provide(CompiledRecipeGraph graph, PlanningContext context) {
        return defaultSnapshot();
    }

    public static BaseBoundarySnapshot defaultSnapshot() {
        BaseBoundarySnapshot snap = cachedDefaultSnapshot;
        if (snap != null) {
            return snap;
        }
        synchronized (DefaultDomainProfileProvider.class) {
            if (cachedDefaultSnapshot == null) {
                cachedDefaultSnapshot = buildDefaultSnapshot();
            }
            return cachedDefaultSnapshot;
        }
    }

    /**
     * Vanilla world acquisition knowledge (bucket-to-fluid equivalents, structure loot templates,
     * and common combat/boss drops). Returns {@link WorldKnowledgeSnapshot#empty} if vanilla
     * item/fluid registries are not bootstrapped in an offline test harness.
     */
    public static WorldKnowledgeSnapshot defaultWorldKnowledgeSafe() {
        WorldKnowledgeSnapshot snap = cachedDefaultWorldKnowledge;
        if (snap != null) {
            return snap;
        }
        synchronized (DefaultDomainProfileProvider.class) {
            if (cachedDefaultWorldKnowledge == null) {
                try {
                    cachedDefaultWorldKnowledge = buildDefaultWorldKnowledge();
                } catch (RuntimeException | LinkageError ignored) {
                    cachedDefaultWorldKnowledge = WorldKnowledgeSnapshot.empty;
                }
            }
            return cachedDefaultWorldKnowledge;
        }
    }

    private static WorldKnowledgeSnapshot buildDefaultWorldKnowledge() {
        return WorldKnowledgeSnapshot.builder()
                .naturalFluid(StackKey.ofFluid(Fluids.WATER))
                .naturalFluid(StackKey.ofFluid(Fluids.LAVA))
                .containerFluidEquivalent(StackKey.ofItem(Items.WATER_BUCKET), StackKey.ofFluid(Fluids.WATER))
                .containerFluidEquivalent(StackKey.ofItem(Items.LAVA_BUCKET), StackKey.ofFluid(Fluids.LAVA))
                // Vanilla structure / archaeology loot templates (self-cloning once found)
                .worldLoot(StackKey.ofItem(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.SENTRY_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.DUNE_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.COAST_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.WILD_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.WARD_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.EYE_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.VEX_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.TIDE_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.SNOUT_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.RIB_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.SPIRE_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.WAYFINDER_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.SHAPER_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.SILENCE_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.RAISER_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.HOST_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.FLOW_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.BOLT_ARMOR_TRIM_SMITHING_TEMPLATE), false)
                .worldLoot(StackKey.ofItem(Items.HEART_OF_THE_SEA), false)
                .worldLoot(StackKey.ofItem(Items.HEAVY_CORE), false)
                .worldLoot(StackKey.ofItem(Items.ECHO_SHARD), false)
                .worldLoot(StackKey.ofItem(Items.ELYTRA), false)
                // Vanilla combat / mob-farm / boss drops
                .mobDrop(StackKey.ofItem(Items.ZOMBIE_HEAD))
                .mobDrop(StackKey.ofItem(Items.SKELETON_SKULL))
                .mobDrop(StackKey.ofItem(Items.WITHER_SKELETON_SKULL))
                .mobDrop(StackKey.ofItem(Items.CREEPER_HEAD))
                .mobDrop(StackKey.ofItem(Items.PIGLIN_HEAD))
                .mobDrop(StackKey.ofItem(Items.DRAGON_HEAD))
                .mobDrop(StackKey.ofItem(Items.DRAGON_BREATH))
                .mobDrop(StackKey.ofItem(Items.NETHER_STAR))
                .mobDrop(StackKey.ofItem(Items.TOTEM_OF_UNDYING))
                .mobDrop(StackKey.ofItem(Items.SHULKER_SHELL))
                .mobDrop(StackKey.ofItem(Items.BLAZE_ROD))
                .mobDrop(StackKey.ofItem(Items.BREEZE_ROD))
                .mobDrop(StackKey.ofItem(Items.ENDER_PEARL))
                .mobDrop(StackKey.ofItem(Items.GHAST_TEAR))
                .mobDrop(StackKey.ofItem(Items.PHANTOM_MEMBRANE))
                .mobDrop(StackKey.ofItem(Items.NAUTILUS_SHELL))
                .build();
    }

    private static BaseBoundarySnapshot buildDefaultSnapshot() {
        Set<StackKey> protectedRare = Set.of(
            StackKey.ofItem(Items.DIAMOND),
            StackKey.ofItem(Items.EMERALD),
            StackKey.ofItem(Items.ANCIENT_DEBRIS),
            StackKey.ofItem(Items.NETHERITE_SCRAP),
            StackKey.ofItem(Items.NETHERITE_INGOT),
            StackKey.ofItem(Items.NETHER_STAR),
            StackKey.ofItem(Items.DRAGON_EGG),
            StackKey.ofItem(Items.ELYTRA),
            StackKey.ofItem(Items.TOTEM_OF_UNDYING),
            StackKey.ofItem(Items.HEART_OF_THE_SEA),
            StackKey.ofItem(Items.HEAVY_CORE),
            StackKey.ofItem(Items.SHULKER_SHELL),
            StackKey.ofItem(Items.ECHO_SHARD),
            StackKey.ofItem(Items.BLAZE_ROD),
            StackKey.ofItem(Items.ENDER_PEARL),
            StackKey.ofItem(Items.GHAST_TEAR),
            // Unobtainable operator / creative / technical blocks (not in certifiedNatural => strictly unacquirable)
            StackKey.ofItem(Items.BARRIER),
            StackKey.ofItem(Items.STRUCTURE_VOID),
            StackKey.ofItem(Items.STRUCTURE_BLOCK),
            StackKey.ofItem(Items.JIGSAW),
            StackKey.ofItem(Items.COMMAND_BLOCK),
            StackKey.ofItem(Items.CHAIN_COMMAND_BLOCK),
            StackKey.ofItem(Items.REPEATING_COMMAND_BLOCK),
            StackKey.ofItem(Items.COMMAND_BLOCK_MINECART),
            StackKey.ofItem(Items.LIGHT),
            StackKey.ofItem(Items.DEBUG_STICK),
            StackKey.ofItem(Items.BEDROCK),
            StackKey.ofItem(Items.SPAWNER),
            StackKey.ofItem(Items.TRIAL_SPAWNER),
            StackKey.ofItem(Items.VAULT),
            StackKey.ofItem(Items.REINFORCED_DEEPSLATE),
            StackKey.ofItem(Items.KNOWLEDGE_BOOK),
            StackKey.ofItem(Items.END_PORTAL_FRAME),
            StackKey.ofItem(Items.BUDDING_AMETHYST)
        );

        Set<StackKey> certifiedNatural = Set.of(
            StackKey.ofItem(Items.COBBLESTONE),
            StackKey.ofItem(Items.COBBLED_DEEPSLATE),
            StackKey.ofItem(Items.DIRT),
            StackKey.ofItem(Items.SAND),
            StackKey.ofItem(Items.RED_SAND),
            StackKey.ofItem(Items.GRAVEL),
            StackKey.ofItem(Items.CLAY_BALL),
            StackKey.ofItem(Items.NETHERRACK),
            StackKey.ofItem(Items.BLACKSTONE),
            StackKey.ofItem(Items.BASALT),
            StackKey.ofItem(Items.SMOOTH_BASALT),
            StackKey.ofItem(Items.SOUL_SAND),
            StackKey.ofItem(Items.SOUL_SOIL),
            StackKey.ofItem(Items.MAGMA_BLOCK),
            StackKey.ofItem(Items.TUFF),
            StackKey.ofItem(Items.CALCITE),
            StackKey.ofItem(Items.DRIPSTONE_BLOCK),
            StackKey.ofItem(Items.POINTED_DRIPSTONE),
            StackKey.ofItem(Items.MOSS_BLOCK),
            StackKey.ofItem(Items.TERRACOTTA),
            StackKey.ofItem(Items.PACKED_ICE),
            StackKey.ofItem(Items.BLUE_ICE),
            StackKey.ofItem(Items.END_STONE),
            StackKey.ofItem(Items.OAK_LOG),
            StackKey.ofItem(Items.SPRUCE_LOG),
            StackKey.ofItem(Items.BIRCH_LOG),
            StackKey.ofItem(Items.JUNGLE_LOG),
            StackKey.ofItem(Items.ACACIA_LOG),
            StackKey.ofItem(Items.DARK_OAK_LOG),
            StackKey.ofItem(Items.MANGROVE_LOG),
            StackKey.ofItem(Items.CHERRY_LOG),
            StackKey.ofItem(Items.CRIMSON_STEM),
            StackKey.ofItem(Items.WARPED_STEM),
            StackKey.ofItem(Items.BAMBOO),
            StackKey.ofItem(Items.SUGAR_CANE),
            StackKey.ofItem(Items.WHEAT),
            StackKey.ofItem(Items.CACTUS),
            StackKey.ofItem(Items.KELP),
            StackKey.ofItem(Items.OBSIDIAN),
            StackKey.ofItem(Items.CRYING_OBSIDIAN),
            StackKey.ofItem(Items.AMETHYST_SHARD),
            StackKey.ofItem(Items.COAL),
            StackKey.ofItem(Items.RAW_COPPER),
            StackKey.ofItem(Items.RAW_IRON),
            StackKey.ofItem(Items.RAW_GOLD),
            StackKey.ofItem(Items.REDSTONE),
            StackKey.ofItem(Items.LAPIS_LAZULI),
            StackKey.ofItem(Items.QUARTZ),
            StackKey.ofItem(Items.DIAMOND),
            StackKey.ofItem(Items.EMERALD),
            StackKey.ofItem(Items.ANCIENT_DEBRIS),
            StackKey.ofItem(Items.NETHER_STAR),
            StackKey.ofItem(Items.DRAGON_EGG),
            StackKey.ofItem(Items.ELYTRA),
            StackKey.ofItem(Items.TOTEM_OF_UNDYING),
            StackKey.ofItem(Items.HEART_OF_THE_SEA),
            StackKey.ofItem(Items.HEAVY_CORE),
            StackKey.ofItem(Items.SHULKER_SHELL),
            StackKey.ofItem(Items.ECHO_SHARD),
            StackKey.ofItem(Items.BLAZE_ROD),
            StackKey.ofItem(Items.ENDER_PEARL),
            StackKey.ofItem(Items.GHAST_TEAR),
            StackKey.ofItem(Items.POISONOUS_POTATO),
            StackKey.ofItem(Items.STRING),
            StackKey.ofItem(Items.LEATHER),
            StackKey.ofItem(Items.FEATHER),
            StackKey.ofItem(Items.FLINT),
            StackKey.ofItem(Items.BONE),
            StackKey.ofItem(Items.GUNPOWDER),
            StackKey.ofItem(Items.SLIME_BALL),
            StackKey.ofItem(Items.GLOWSTONE_DUST),
            StackKey.ofItem(Items.NETHER_WART),
            StackKey.ofItem(Items.HONEYCOMB),
            StackKey.ofItem(Items.HONEY_BOTTLE),
            StackKey.ofItem(Items.INK_SAC),
            StackKey.ofItem(Items.GLOW_INK_SAC),
            StackKey.ofItem(Items.EGG),
            StackKey.ofItem(Items.MILK_BUCKET),
            StackKey.ofItem(Items.SNOWBALL),
            StackKey.ofItem(Items.ICE),
            StackKey.ofItem(Items.SPIDER_EYE),
            StackKey.ofItem(Items.ROTTEN_FLESH),
            StackKey.ofItem(Items.PHANTOM_MEMBRANE),
            StackKey.ofItem(Items.PRISMARINE_SHARD),
            StackKey.ofItem(Items.PRISMARINE_CRYSTALS),
            StackKey.ofItem(Items.NAUTILUS_SHELL),
            StackKey.ofItem(Items.BREEZE_ROD),
            StackKey.ofItem(Items.CHORUS_FRUIT),
            StackKey.ofItem(Items.WATER_BUCKET),
            StackKey.ofItem(Items.LAVA_BUCKET),
            StackKey.ofFluid(Fluids.WATER),
            StackKey.ofFluid(Fluids.LAVA)
        );

        TreeMap<StackKey, BaseContract> contracts = new TreeMap<>();
        putBase(contracts, StackKey.ofItem(Items.COBBLESTONE), 0.5, 0.2, 0.1, 1.0);
        putBase(contracts, StackKey.ofItem(Items.OAK_LOG), 1.0, 0.5, 0.2, 1.5);
        putBase(contracts, StackKey.ofFluid(Fluids.WATER), 1e-5, 0.0, 0.0, 0.2);

        List<BaseBoundarySnapshot.PartialOrderConstraint> orders = List.of(
            new BaseBoundarySnapshot.PartialOrderConstraint(
                StackKey.ofItem(Items.COBBLESTONE),
                StackKey.ofItem(Items.IRON_INGOT),
                4.0
            ),
            new BaseBoundarySnapshot.PartialOrderConstraint(
                StackKey.ofItem(Items.IRON_INGOT),
                StackKey.ofItem(Items.GOLD_INGOT),
                4.0
            ),
            new BaseBoundarySnapshot.PartialOrderConstraint(
                StackKey.ofItem(Items.GOLD_INGOT),
                StackKey.ofItem(Items.DIAMOND),
                12.0
            )
        );
        return new BaseBoundarySnapshot(
            contracts,
            Set.of(),
            protectedRare,
            certifiedNatural,
            orders
        );
    }

    private static void putBase(
        Map<StackKey, BaseContract> map,
        StackKey key,
        double unitSec,
        double floorSec,
        double scarcity,
        double fixedDelivery
    ) {
        map.put(
            key,
            new BaseContract(key, unitSec, floorSec, scarcity, fixedDelivery, Long.MAX_VALUE, false, "cirrus:default_base")
        );
    }
}
