package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.WorldKnowledgeSnapshot;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.material.Fluid;

import java.util.Objects;

/**
 * Minecraft-aware fluent helper for mod integrations constructing pure {@link WorldKnowledgeSnapshot}s
 * from strongly-typed {@link ItemLike} and {@link Fluid} registry references.
 */
public final class IntegrationWorldKnowledge {

    private final WorldKnowledgeSnapshot.Builder delegate = WorldKnowledgeSnapshot.builder();

    private IntegrationWorldKnowledge() {}

    public static IntegrationWorldKnowledge builder() {
        return new IntegrationWorldKnowledge();
    }

    public IntegrationWorldKnowledge naturalResource(ItemLike item) {
        delegate.naturalResource(ComponentStackKey.ofItem(Objects.requireNonNull(item, "item").asItem()));
        return this;
    }

    public IntegrationWorldKnowledge naturalFluid(Fluid fluid) {
        delegate.naturalFluid(ComponentStackKey.ofFluid(Objects.requireNonNull(fluid, "fluid")));
        return this;
    }

    public IntegrationWorldKnowledge worldLoot(ItemLike item, boolean reusableCatalyst) {
        delegate.worldLoot(ComponentStackKey.ofItem(Objects.requireNonNull(item, "item").asItem()), reusableCatalyst);
        return this;
    }

    public IntegrationWorldKnowledge mobDrop(ItemLike item) {
        delegate.mobDrop(ComponentStackKey.ofItem(Objects.requireNonNull(item, "item").asItem()));
        return this;
    }

    public IntegrationWorldKnowledge inWorldFacility(ItemLike item) {
        delegate.inWorldFacility(ComponentStackKey.ofItem(Objects.requireNonNull(item, "item").asItem()));
        return this;
    }

    public IntegrationWorldKnowledge hiddenTimeSystem(Namespace systemId) {
        delegate.hiddenTimeSystem(systemId);
        return this;
    }

    public WorldKnowledgeSnapshot build() {
        return delegate.build();
    }
}
