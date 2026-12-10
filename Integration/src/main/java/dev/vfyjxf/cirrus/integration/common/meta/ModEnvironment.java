package dev.vfyjxf.cirrus.integration.common.meta;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;
import org.apache.maven.artifact.versioning.ArtifactVersion;

import java.util.Optional;

/**
 * Runtime environment probe used to evaluate {@link ModDependency} and {@link LoadCondition}.
 * Abstracted so metadata checks can be evaluated against real NeoForge runtime state or synthetic test environments.
 */
public interface ModEnvironment {

    boolean isModLoaded(String modId);

    Optional<ArtifactVersion> modVersion(String modId);

    Dist dist();

    static ModEnvironment neoforge() {
        return NeoForgeModEnvironment.instance;
    }

    final class NeoForgeModEnvironment implements ModEnvironment {

        static final NeoForgeModEnvironment instance = new NeoForgeModEnvironment();

        private NeoForgeModEnvironment() {}

        @Override
        public boolean isModLoaded(String modId) {
            ModList modList = ModList.get();
            return modList != null && modList.isLoaded(modId);
        }

        @Override
        public Optional<ArtifactVersion> modVersion(String modId) {
            ModList modList = ModList.get();
            if (modList == null) {
                return Optional.empty();
            }
            return modList.getModContainerById(modId)
                    .map(ModContainer::getModInfo)
                    .map(info -> info.getVersion());
        }

        @Override
        public Dist dist() {
            return FMLEnvironment.dist;
        }
    }
}
