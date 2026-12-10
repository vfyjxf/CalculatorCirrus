package dev.vfyjxf.cirrus.planning.core.cost;

import dev.vfyjxf.cirrus.api.planning.cost.SystemCostTier;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure tag-driven system cost tier mapping (zero hardcoded mod/system names).
 * Uses Cirrus {@link RecipeSystemTags} passed via recipe metadata.
 */
public final class SystemCostTiers {

    public record TierDefaults(
        double humanSecondsPerBatch,
        double passiveSecondsPerBatch,
        double machineSetupCapital,
        double machineSetupHumanSeconds,
        double lineSetupCapital,
        double lineSetupHumanSeconds
    ) {}

    private record TierCacheEntry(Set<?> key, SystemCostTier tier) {}

    private static final int tierCacheMask = 255;
    private static final TierCacheEntry[] tierCache = new TierCacheEntry[tierCacheMask + 1];
    private static final Class<?> unmodSetClass = Collections.unmodifiableSet(new HashSet<>()).getClass();
    private static final Class<?> unmodSortedSetClass = Collections.unmodifiableSortedSet(new TreeSet<>()).getClass();
    private static final Class<?> unmodNavSetClass = Collections.unmodifiableNavigableSet(new TreeSet<>()).getClass();

    // passiveSecondsPerBatch is 0.0: real recipe time comes strictly from recipe metadata;
    // humanSecondsPerBatch / setup fields act as dimensionless effort factors for solver ranking.
    private static final TierDefaults t0 = new TierDefaults(3.0, 0.0, 2.0, 5.0, 18.0, 35.0);
    private static final TierDefaults t1 = new TierDefaults(2.0, 0.0, 15.0, 20.0, 35.0, 55.0);
    private static final TierDefaults t2 = new TierDefaults(1.5, 0.0, 60.0, 90.0, 90.0, 140.0);
    private static final TierDefaults t3 = new TierDefaults(1.0, 0.0, 180.0, 300.0, 220.0, 360.0);
    private static final TierDefaults t4 = new TierDefaults(5.0, 0.0, 500.0, 900.0, 600.0, 1000.0);

    private SystemCostTiers() {}

    public static SystemCostTier tierOfSystemTags(Set<Namespace> systemTags) {
        if (systemTags == null || systemTags.isEmpty()) {
            return SystemCostTier.t2MidTechSingleMachine;
        }
        boolean cacheable = isKnownImmutableSet(systemTags);
        int slot = 0;
        if (cacheable) {
            slot = System.identityHashCode(systemTags) & tierCacheMask;
            TierCacheEntry cached = tierCache[slot];
            if (cached != null && cached.key == systemTags) {
                return cached.tier;
            }
        }
        SystemCostTier computed = computeTierSinglePass(systemTags);
        if (cacheable) {
            tierCache[slot] = new TierCacheEntry(systemTags, computed);
        }
        return computed;
    }

    private static boolean isKnownImmutableSet(Set<Namespace> set) {
        Class<?> cls = set.getClass();
        return cls == unmodSetClass
                || cls == unmodSortedSetClass
                || cls == unmodNavSetClass
                || cls.getName().startsWith("java.util.ImmutableCollections$");
    }

    private static SystemCostTier computeTierSinglePass(Set<Namespace> systemTags) {
        boolean hasHand = false;
        boolean hasVanilla = false;
        boolean hasAuto = false;
        for (Namespace tag : systemTags) {
            if (RecipeSystemTags.heavyMultiblock.equals(tag) || RecipeSystemTags.optIn.equals(tag)) {
                return SystemCostTier.t4HeavySpecialized;
            }
            if (RecipeSystemTags.handOperable.equals(tag)) {
                hasHand = true;
            } else if (RecipeSystemTags.vanilla.equals(tag)) {
                hasVanilla = true;
            } else if (RecipeSystemTags.automatable.equals(tag)) {
                hasAuto = true;
            }
        }
        if (hasHand) {
            return SystemCostTier.t0HandWorkshop;
        }
        if (hasVanilla) {
            return SystemCostTier.t1BasicStaticMachine;
        }
        if (hasAuto) {
            return SystemCostTier.t3AutomatedFactoryLine;
        }
        return SystemCostTier.t2MidTechSingleMachine;
    }

    public static SystemCostTier tierOfSystem(Namespace systemId) {
        return tierOfSystemTags(Set.of());
    }

    public static TierDefaults defaultsFor(SystemCostTier tier) {
        return switch (tier) {
            case t0HandWorkshop -> t0;
            case t1BasicStaticMachine -> t1;
            case t2MidTechSingleMachine -> t2;
            case t3AutomatedFactoryLine -> t3;
            case t4HeavySpecialized -> t4;
        };
    }

    public static int systemPriority(Set<Namespace> systemTags) {
        if (systemTags == null || systemTags.isEmpty()) {
            return 3;
        }
        if (systemTags.contains(RecipeSystemTags.handOperable) && systemTags.contains(RecipeSystemTags.vanilla)) return 0;
        if (systemTags.contains(RecipeSystemTags.vanilla)) return 1;
        if (systemTags.contains(RecipeSystemTags.handOperable)) return 2;
        return 3;
    }
}
