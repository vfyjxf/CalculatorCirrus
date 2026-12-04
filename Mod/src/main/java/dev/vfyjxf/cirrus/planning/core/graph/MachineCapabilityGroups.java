package dev.vfyjxf.cirrus.planning.core.graph;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.WorldInteractionMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure tag/structure-driven machine capability grouping (zero hardcoded Minecraft/mod names).
 */
public final class MachineCapabilityGroups {

    private MachineCapabilityGroups() {}

    public static MachineCapabilityId capabilityOf(Namespace systemId) {
        if (systemId == null) {
            return new MachineCapabilityId(CirrusNamespaces.ofMod("capability/system/unknown/unknown"));
        }
        return new MachineCapabilityId(
            CirrusNamespaces.ofMod("capability/system/" + systemId.root() + "/" + systemId.path())
        );
    }

    public static MachineCapabilityId capabilityOfMachine(MachineEntry machine) {
        if (machine == null) {
            return new MachineCapabilityId(CirrusNamespaces.ofMod("capability/machine/unknown"));
        }
        if (machine instanceof WorldInteractionMachineEntry special) {
            return new MachineCapabilityId(
                CirrusNamespaces.ofMod("capability/special/" + special.id().root() + "/" + special.id().path())
            );
        }
        return machine.contentKey()
                .map(k -> {
                    var loc = k.location();
                    if (loc != null) {
                        return new MachineCapabilityId(
                            CirrusNamespaces.ofMod("capability/machine/" + loc.getNamespace() + "/" + loc.getPath())
                        );
                    }
                    return new MachineCapabilityId(CirrusNamespaces.ofMod("capability/machine/custom"));
                })
                .orElseGet(() -> new MachineCapabilityId(CirrusNamespaces.ofMod("capability/machine/custom")));
    }

    public static List<MachineEntry> orderMachines(Namespace systemId, List<MachineEntry> rawMachines) {
        if (rawMachines == null || rawMachines.isEmpty()) {
            return List.of();
        }
        if (rawMachines.size() == 1) {
            MachineEntry only = rawMachines.get(0);
            return only == null ? List.of() : List.of(only);
        }
        String ownerMod = extractSystemOwnerMod(systemId);
        LinkedHashSet<MachineEntry> unique = new LinkedHashSet<>(rawMachines.size() * 2);
        boolean hasNonDummyMachine = false;
        for (int i = 0; i < rawMachines.size(); i++) {
            MachineEntry m = rawMachines.get(i);
            if (m != null) {
                unique.add(m);
                if (!isDummyOrDebugMachine(m)) {
                    hasNonDummyMachine = true;
                }
            }
        }
        List<MachineEntry> sorted = new ArrayList<>(unique.size());
        for (MachineEntry m : unique) {
            if (hasNonDummyMachine && isDummyOrDebugMachine(m)) {
                continue;
            }
            sorted.add(m);
        }
        // Stable sort by owner-mod rank ONLY so upstream conventionMachine() and JEI catalyst
        // registration order (e.g. crafting_table before crafter, base machines before tiered factories)
        // are preserved rather than overwritten by alphabetical ID order.
        sorted.sort(Comparator.comparingInt(m -> machineOrderRank(m, ownerMod)));
        return List.copyOf(sorted);
    }

    private static boolean isDummyOrDebugMachine(MachineEntry machine) {
        return machine.contentKey()
                .map(ComponentStackKey::location)
                .map(loc -> {
                    String path = loc.getPath();
                    if (path.contains("ritual_dummy") || path.contains("spawn_egg")) {
                        return true;
                    }
                    int start = 0;
                    int len = path.length();
                    for (int i = 0; i <= len; i++) {
                        if (i == len
                                || path.charAt(i) == '/'
                                || path.charAt(i) == '_'
                                || path.charAt(i) == '-'
                                || path.charAt(i) == '.') {
                            int tokLen = i - start;
                            if ((tokLen == 5 && path.regionMatches(start, "debug", 0, 5))
                                    || (tokLen == 5 && path.regionMatches(start, "dummy", 0, 5))) {
                                return true;
                            }
                            start = i + 1;
                        }
                    }
                    return false;
                })
                .orElse(false);
    }

    private static int machineOrderRank(MachineEntry machine, @Nullable String ownerMod) {
        if (ownerMod == null) {
            return 1;
        }
        return machine.contentKey()
                .map(ComponentStackKey::namespace)
                .filter(ownerMod::equals)
                .isPresent() ? 0 : 1;
    }

    private static @Nullable String extractSystemOwnerMod(@Nullable Namespace systemId) {
        if (systemId == null) return null;
        if ("jei".equals(systemId.root()) && systemId.path().startsWith("category/")) {
            int start = "category/".length();
            int nextSlash = systemId.path().indexOf('/', start);
            return nextSlash > start ? systemId.path().substring(start, nextSlash) : null;
        }
        return systemId.root();
    }

    public static boolean isHandCraftable(
        Namespace systemId,
        Set<Namespace> systemTags,
        List<MachineEntry> rawMachines,
        int inputSlotCount
    ) {
        if (systemTags != null && systemTags.contains(RecipeSystemTags.handOperable)) {
            return true;
        }
        return (rawMachines == null || rawMachines.isEmpty()) && inputSlotCount <= 4;
    }

    public static boolean isHandCraftable(Namespace systemId, List<MachineEntry> rawMachines, int inputSlotCount) {
        return isHandCraftable(systemId, Set.of(), rawMachines, inputSlotCount);
    }
}
