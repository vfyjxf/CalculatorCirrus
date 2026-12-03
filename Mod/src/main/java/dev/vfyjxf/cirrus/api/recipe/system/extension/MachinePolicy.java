package dev.vfyjxf.cirrus.api.recipe.system.extension;

import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cloudlib.util.Checks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Composable per-recipe policy transforming a system's default machine list into the effective
 * compatible machine list for a specific recipe (e.g., restricting a modded {@code minecraft:crafting}
 * recipe to a specialized crafting table instead of the vanilla crafting table).
 */
@FunctionalInterface
public interface MachinePolicy {

    MachinePolicy identity = base -> base;

    List<MachineEntry> apply(List<MachineEntry> baseMachines);

    default MachinePolicy andThen(MachinePolicy next) {
        Checks.checkNotNull(next, "next");
        if (this == identity) {
            return next;
        }
        if (next == identity) {
            return this;
        }
        return base -> sanitize(next.apply(sanitize(this.apply(base))));
    }

    /** Replaces the machine list with only the specified allowed machines (in order). */
    static MachinePolicy restrictTo(MachineEntry... allowed) {
        Checks.checkNotNull(allowed, "allowed");
        return restrictTo(List.of(allowed));
    }

    /** Replaces the machine list with only the specified allowed machines (in order). */
    static MachinePolicy restrictTo(Collection<MachineEntry> allowed) {
        Checks.checkNotNull(allowed, "allowed");
        List<MachineEntry> snapshot = sanitize(allowed);
        return ignored -> snapshot;
    }

    /** Appends additional machines to the system's candidate machine list. */
    static MachinePolicy add(MachineEntry... extra) {
        Checks.checkNotNull(extra, "extra");
        return add(List.of(extra));
    }

    /** Appends additional machines to the system's candidate machine list. */
    static MachinePolicy add(Collection<MachineEntry> extra) {
        Checks.checkNotNull(extra, "extra");
        List<MachineEntry> snapshot = sanitize(extra);
        if (snapshot.isEmpty()) {
            return identity;
        }
        return base -> {
            LinkedHashSet<MachineEntry> merged = new LinkedHashSet<>(base.size() + snapshot.size());
            for (MachineEntry entry : base) {
                if (entry != null && !entry.isEmpty()) {
                    merged.add(entry);
                }
            }
            merged.addAll(snapshot);
            return List.copyOf(merged);
        };
    }

    /** Removes the specified machines from the recipe's compatible machine list. */
    static MachinePolicy exclude(MachineEntry... excluded) {
        Checks.checkNotNull(excluded, "excluded");
        return exclude(List.of(excluded));
    }

    /** Removes the specified machines from the recipe's compatible machine list. */
    static MachinePolicy exclude(Collection<MachineEntry> excluded) {
        Checks.checkNotNull(excluded, "excluded");
        Set<MachineEntry> banSet = Set.copyOf(sanitize(excluded));
        if (banSet.isEmpty()) {
            return identity;
        }
        return base -> {
            List<MachineEntry> out = new ArrayList<>(base.size());
            for (MachineEntry entry : base) {
                if (entry != null && !entry.isEmpty() && !banSet.contains(entry)) {
                    out.add(entry);
                }
            }
            return List.copyOf(out);
        };
    }

    /** Retains only machines matching the given predicate. */
    static MachinePolicy filter(Predicate<MachineEntry> predicate) {
        Checks.checkNotNull(predicate, "predicate");
        return base -> {
            List<MachineEntry> out = new ArrayList<>(base.size());
            for (MachineEntry entry : base) {
                if (entry != null && !entry.isEmpty() && predicate.test(entry)) {
                    out.add(entry);
                }
            }
            return List.copyOf(out);
        };
    }

    /** Promotes (or prepends) a preferred convention machine to index 0 for this recipe. */
    static MachinePolicy preferConvention(MachineEntry preferred) {
        Checks.checkNotNull(preferred, "preferred");
        if (preferred.isEmpty()) {
            return identity;
        }
        return base -> {
            LinkedHashSet<MachineEntry> ordered = new LinkedHashSet<>(base.size() + 1);
            ordered.add(preferred);
            for (MachineEntry entry : base) {
                if (entry != null && !entry.isEmpty()) {
                    ordered.add(entry);
                }
            }
            return List.copyOf(ordered);
        };
    }

    static List<MachineEntry> sanitize(Collection<MachineEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<MachineEntry> unique = new LinkedHashSet<>(entries.size());
        for (MachineEntry entry : entries) {
            if (entry != null && !entry.isEmpty()) {
                unique.add(entry);
            }
        }
        return unique.isEmpty() ? List.of() : List.copyOf(unique);
    }
}
