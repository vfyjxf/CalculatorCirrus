package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.integration.common.meta.IntegrationGuard;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.integration.common.meta.LoadCondition;
import dev.vfyjxf.cirrus.integration.common.meta.MetadataWitness;
import dev.vfyjxf.cirrus.integration.common.meta.ModDependency;
import dev.vfyjxf.cirrus.integration.common.meta.ModEnvironment;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.neoforged.api.distmarker.Dist;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class IntegrationMetadataGuardTest {

    private static ModEnvironment env(Dist dist, Map<String, String> loadedMods) {
        return new ModEnvironment() {
            @Override
            public boolean isModLoaded(String modId) {
                return loadedMods.containsKey(modId);
            }

            @Override
            public Optional<ArtifactVersion> modVersion(String modId) {
                String raw = loadedMods.get(modId);
                return raw == null ? Optional.empty() : Optional.of(new DefaultArtifactVersion(raw));
            }

            @Override
            public Dist dist() {
                return dist;
            }
        };
    }

    @Test
    void modDependencyEvaluatesVersionRangeAndConstraintSemantics() {
        ModEnvironment activeEnv = env(Dist.CLIENT, Map.of("mekanism", "10.7.19"));
        ModEnvironment oldEnv = env(Dist.CLIENT, Map.of("mekanism", "10.4.0"));
        ModEnvironment emptyEnv = env(Dist.CLIENT, Map.of());

        ModDependency optReq = ModDependency.optionalRequired("mekanism").withVersionRange("[10.7.0,)");
        assertTrue(optReq.evaluate(activeEnv) instanceof ModDependency.CheckOutcome.Satisfied);
        assertTrue(optReq.evaluate(oldEnv) instanceof ModDependency.CheckOutcome.Skipped);
        assertTrue(optReq.evaluate(emptyEnv) instanceof ModDependency.CheckOutcome.Skipped);

        ModDependency hardReq = ModDependency.required("jei").withVersionRange("[19.0.0,)");
        assertTrue(hardReq.evaluate(emptyEnv) instanceof ModDependency.CheckOutcome.Fatal);

        ModDependency softOpt = ModDependency.optional("mekanismgenerators");
        assertTrue(softOpt.evaluate(emptyEnv) instanceof ModDependency.CheckOutcome.Satisfied);
    }

    @Test
    void typeclassWitnessSupportsExternalMetadataCheckingWithoutAnnotations() {
        record ExternalAddon(String modId) {}

        MetadataWitness<ExternalAddon> witness = addon -> IntegrationMetadata
                .builder(Namespace.of("test", addon.modId()))
                .whenModLoaded(addon.modId())
                .clientOnly()
                .build();

        IntegrationGuard clientWithAe2 = IntegrationGuard.of(env(Dist.CLIENT, Map.of("ae2", "19.2.17")));
        IntegrationGuard serverWithAe2 = IntegrationGuard.of(env(Dist.DEDICATED_SERVER, Map.of("ae2", "19.2.17")));

        ExternalAddon addon = new ExternalAddon("ae2");
        assertTrue(clientWithAe2.isActive(addon, witness));
        assertFalse(serverWithAe2.isActive(addon, witness));
    }

    @Test
    void integrationFeatureNeverInvokesRegistrarFactoryWhenSkippedOrFatal() {
        AtomicInteger factoryCalls = new AtomicInteger();
        IntegrationMetadata optMeta = IntegrationMetadata.builder(Namespace.of("test", "feature"))
                .whenModLoaded("occultism")
                .condition(LoadCondition.anyMod("occultism"))
                .build();
        IntegrationFeature feature = IntegrationFeature.of(optMeta, () -> {
            factoryCalls.incrementAndGet();
            return new IntegrationRegistrar() {};
        });

        IntegrationGuard withoutMod = IntegrationGuard.of(env(Dist.CLIENT, Map.of()));
        assertTrue(feature.resolve(withoutMod).isEmpty());
        assertEquals(0, factoryCalls.get());

        IntegrationMetadata fatalMeta = IntegrationMetadata.builder(Namespace.of("test", "fatal"))
                .requireMod("jei")
                .build();
        assertThrows(IllegalStateException.class, () -> withoutMod.isActive(fatalMeta));
    }

    @Test
    void machineEntriesParseIdRejectsMalformedStrings() {
        assertThrows(IllegalArgumentException.class, () -> MachineEntries.parseId(""));
        assertThrows(IllegalArgumentException.class, () -> MachineEntries.parseId("INVALID UPPERCASE:ID"));
        assertEquals("mekanism:crusher", MachineEntries.parseId("mekanism:crusher").toString());
    }
}
