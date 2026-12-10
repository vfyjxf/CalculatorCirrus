package dev.vfyjxf.cirrus.integration.xycraft;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;
import tv.soaryn.xycraft.core.content.recipe.ChanceOutput;
import tv.soaryn.xycraft.machines.content.recipes.producers.arkmelter.ArkMelterRecipe;
import tv.soaryn.xycraft.machines.content.recipes.producers.atmospheric.AtmosphericVacuumRecipe;
import tv.soaryn.xycraft.machines.content.recipes.producers.blender.BlenderRecipe;
import tv.soaryn.xycraft.machines.content.recipes.producers.centrifuge.CentrifugeRecipe;
import tv.soaryn.xycraft.machines.content.recipes.producers.crusher.CrusherRecipe;
import tv.soaryn.xycraft.machines.content.recipes.producers.cryochamber.CryoChamberRecipe;
import tv.soaryn.xycraft.machines.content.recipes.producers.oretap.OreTapRecipe;
import tv.soaryn.xycraft.machines.content.recipes.producers.refinery.RefineryRecipe;
import tv.soaryn.xycraft.machines.content.recipes.producers.squasher.SquasherRecipe;
import tv.soaryn.xycraft.machines.content.registries.MachinesContent;
import tv.soaryn.xycraft.machines.content.registries.MachinesRecipeTypes;

import java.util.Set;

/**
 * Strongly-typed {@link BasicVanillaSystem} suite for XyCraft Machines producer recipe types
 * ({@code crusher}, {@code squasher}, {@code refinery}, {@code centrifuge}, {@code blender},
 * {@code cryochamber}, {@code arkmelter}, {@code oretap}, {@code atmospheric_vacuum}).
 */
final class XyCraftProducerSystems {

    private XyCraftProducerSystems() {
    }

    private static MachineEntry defaultMachine() {
        return MachineEntries.of(MachinesContent.Block.MachineBase);
    }

    static final class CrusherSystem extends BasicVanillaSystem<CrusherRecipe> {
        static final Namespace systemId = Namespace.of("xycraft_machines", "crusher");
        static final RecipeSystemKey<RecipeHolder<CrusherRecipe>> key = RecipeSystemKey.ofHolder(systemId);

        CrusherSystem() {
            super(systemId, MachinesRecipeTypes.Crusher.type());
        }

        @Override
        public MachineEntry conventionMachine() {
            return defaultMachine();
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CrusherRecipe> recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CrusherRecipe> holder) {
            CrusherRecipe recipe = holder.value();
            InputContent input = InputContent.fromItemIngredient(recipe.input());
            if (input.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                    .input(input);
            XyCraftRuleHelper.addTicks(builder, recipe.ticks());

            int outputCount = 0;
            for (ChanceOutput result : recipe.results()) {
                if (result != null && !result.output().isEmpty()) {
                    int rawChance = Byte.toUnsignedInt(result.chance());
                    float chance = rawChance >= 100
                            ? RecipeContent.MAX_CHANCE
                            : Math.max(RecipeContent.MIN_CHANCE, rawChance / 100.0f);
                    builder.output(OutputContent.fromItemStack(result.output(), result.output().getCount(), chance));
                    outputCount++;
                }
            }
            if (outputCount == 0) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            return ResolveResult.resolved(builder.build());
        }
    }

    static final class SquasherSystem extends BasicVanillaSystem<SquasherRecipe> {
        static final Namespace systemId = Namespace.of("xycraft_machines", "squasher");
        static final RecipeSystemKey<RecipeHolder<SquasherRecipe>> key = RecipeSystemKey.ofHolder(systemId);

        SquasherSystem() {
            super(systemId, MachinesRecipeTypes.Squasher.type());
        }

        @Override
        public MachineEntry conventionMachine() {
            return defaultMachine();
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<SquasherRecipe> recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<SquasherRecipe> holder) {
            SquasherRecipe recipe = holder.value();
            InputContent input = InputContent.fromItemIngredient(recipe.input());
            if (input.isEmpty() || recipe.result().isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                    .input(input)
                    .output(OutputContent.fromItemStack(recipe.result()));
            XyCraftRuleHelper.addTicks(builder, recipe.ticks());
            return ResolveResult.resolved(builder.build());
        }
    }

    static final class RefinerySystem extends BasicVanillaSystem<RefineryRecipe> {
        static final Namespace systemId = Namespace.of("xycraft_machines", "refinery");
        static final RecipeSystemKey<RecipeHolder<RefineryRecipe>> key = RecipeSystemKey.ofHolder(systemId);

        RefinerySystem() {
            super(systemId, MachinesRecipeTypes.Refinery.type());
        }

        @Override
        public MachineEntry conventionMachine() {
            return defaultMachine();
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<RefineryRecipe> recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<RefineryRecipe> holder) {
            RefineryRecipe recipe = holder.value();
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
            int inputs = 0;
            InputContent inA = XyCraftRuleHelper.fromEitherInput(recipe.inputA());
            if (!inA.isEmpty()) {
                builder.input(inA);
                inputs++;
            }
            if (recipe.inputB().isPresent()) {
                InputContent inB = XyCraftRuleHelper.fromEitherInput(recipe.inputB().get());
                if (!inB.isEmpty()) {
                    builder.input(inB);
                    inputs++;
                }
            }
            int outputs = 0;
            OutputContent outA = XyCraftRuleHelper.fromEitherOutput(recipe.outputA());
            if (!outA.isEmpty()) {
                builder.output(outA);
                outputs++;
            }
            if (recipe.outputB().isPresent()) {
                OutputContent outB = XyCraftRuleHelper.fromEitherOutput(recipe.outputB().get());
                if (!outB.isEmpty()) {
                    builder.output(outB);
                    outputs++;
                }
            }
            if (inputs == 0 || outputs == 0) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            XyCraftRuleHelper.addTicks(builder, recipe.ticks());
            return ResolveResult.resolved(builder.build());
        }
    }

    static final class CentrifugeSystem extends BasicVanillaSystem<CentrifugeRecipe> {
        static final Namespace systemId = Namespace.of("xycraft_machines", "centrifuge");
        static final RecipeSystemKey<RecipeHolder<CentrifugeRecipe>> key = RecipeSystemKey.ofHolder(systemId);

        CentrifugeSystem() {
            super(systemId, MachinesRecipeTypes.Centrifuge.type());
        }

        @Override
        public MachineEntry conventionMachine() {
            return defaultMachine();
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CentrifugeRecipe> recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CentrifugeRecipe> holder) {
            CentrifugeRecipe recipe = holder.value();
            InputContent input = XyCraftRuleHelper.fromEitherInput(recipe.input());
            if (input.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                    .input(input);
            int outputs = 0;
            OutputContent outA = XyCraftRuleHelper.fromEitherOutput(recipe.outputA());
            if (!outA.isEmpty()) {
                builder.output(outA);
                outputs++;
            }
            if (recipe.outputB().isPresent()) {
                OutputContent outB = XyCraftRuleHelper.fromEitherOutput(recipe.outputB().get());
                if (!outB.isEmpty()) {
                    builder.output(outB);
                    outputs++;
                }
            }
            if (outputs == 0) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            XyCraftRuleHelper.addTicks(builder, recipe.ticks());
            return ResolveResult.resolved(builder.build());
        }
    }

    static final class BlenderSystem extends BasicVanillaSystem<BlenderRecipe> {
        static final Namespace systemId = Namespace.of("xycraft_machines", "blender");
        static final RecipeSystemKey<RecipeHolder<BlenderRecipe>> key = RecipeSystemKey.ofHolder(systemId);

        BlenderSystem() {
            super(systemId, MachinesRecipeTypes.Blender.type());
        }

        @Override
        public MachineEntry conventionMachine() {
            return defaultMachine();
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<BlenderRecipe> recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<BlenderRecipe> holder) {
            BlenderRecipe recipe = holder.value();
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
            int inputs = 0;
            InputContent inA = XyCraftRuleHelper.fromEitherInput(recipe.inputA());
            if (!inA.isEmpty()) {
                builder.input(inA);
                inputs++;
            }
            if (recipe.inputB().isPresent()) {
                InputContent inB = XyCraftRuleHelper.fromEitherInput(recipe.inputB().get());
                if (!inB.isEmpty()) {
                    builder.input(inB);
                    inputs++;
                }
            }
            OutputContent out = XyCraftRuleHelper.fromEitherOutput(recipe.output());
            if (inputs == 0 || out.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            XyCraftRuleHelper.addTicks(builder, recipe.ticks());
            builder.output(out);
            return ResolveResult.resolved(builder.build());
        }
    }

    static final class CryoChamberSystem extends BasicVanillaSystem<CryoChamberRecipe> {
        static final Namespace systemId = Namespace.of("xycraft_machines", "cryochamber");
        static final RecipeSystemKey<RecipeHolder<CryoChamberRecipe>> key = RecipeSystemKey.ofHolder(systemId);

        CryoChamberSystem() {
            super(systemId, MachinesRecipeTypes.CryoChamber.type());
        }

        @Override
        public MachineEntry conventionMachine() {
            return defaultMachine();
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CryoChamberRecipe> recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CryoChamberRecipe> holder) {
            CryoChamberRecipe recipe = holder.value();
            InputContent input = XyCraftRuleHelper.fromEitherInput(recipe.input());
            OutputContent output = XyCraftRuleHelper.fromEitherOutput(recipe.output());
            if (input.isEmpty() || output.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                    .input(input)
                    .output(output);
            XyCraftRuleHelper.addTicks(builder, recipe.ticks());
            return ResolveResult.resolved(builder.build());
        }
    }

    static final class ArkMelterSystem extends BasicVanillaSystem<ArkMelterRecipe> {
        static final Namespace systemId = Namespace.of("xycraft_machines", "arkmelter");
        static final RecipeSystemKey<RecipeHolder<ArkMelterRecipe>> key = RecipeSystemKey.ofHolder(systemId);

        ArkMelterSystem() {
            super(systemId, MachinesRecipeTypes.ArkMelter.type());
        }

        @Override
        public MachineEntry conventionMachine() {
            return defaultMachine();
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<ArkMelterRecipe> recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<ArkMelterRecipe> holder) {
            ArkMelterRecipe recipe = holder.value();
            InputContent input = XyCraftRuleHelper.fromEitherInput(recipe.input());
            OutputContent output = XyCraftRuleHelper.fromEitherOutput(recipe.output());
            if (input.isEmpty() || output.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                    .input(input)
                    .output(output);
            XyCraftRuleHelper.addTicks(builder, recipe.ticks());
            return ResolveResult.resolved(builder.build());
        }
    }

    static final class OreTapSystem extends BasicVanillaSystem<OreTapRecipe> {
        static final Namespace systemId = Namespace.of("xycraft_machines", "oretap");
        static final RecipeSystemKey<RecipeHolder<OreTapRecipe>> key = RecipeSystemKey.ofHolder(systemId);

        OreTapSystem() {
            super(systemId, MachinesRecipeTypes.OreTap.type());
        }

        @Override
        public MachineEntry conventionMachine() {
            return defaultMachine();
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<OreTapRecipe> recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<OreTapRecipe> holder) {
            OreTapRecipe recipe = holder.value();
            OutputContent output = XyCraftRuleHelper.fromEitherOutput(recipe.output());
            if (output.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                    .output(output);
            XyCraftRuleHelper.addRuleCatalyst(builder, "target", recipe.rule());
            XyCraftRuleHelper.addTicks(builder, recipe.ticks());
            return ResolveResult.resolved(builder.build());
        }
    }

    static final class AtmosphericVacuumSystem extends BasicVanillaSystem<AtmosphericVacuumRecipe> {
        static final Namespace systemId = Namespace.of("xycraft_machines", "atmospheric_vacuum");
        static final RecipeSystemKey<RecipeHolder<AtmosphericVacuumRecipe>> key = RecipeSystemKey.ofHolder(systemId);

        AtmosphericVacuumSystem() {
            super(systemId, MachinesRecipeTypes.AtmosphericVacuum.type());
        }

        @Override
        public MachineEntry conventionMachine() {
            return MachineEntries.of(MachinesContent.Block.NitrogenExtractor);
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<AtmosphericVacuumRecipe> recipe) {
            return null;
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<AtmosphericVacuumRecipe> holder) {
            AtmosphericVacuumRecipe recipe = holder.value();
            OutputContent output = XyCraftRuleHelper.fromEitherOutput(recipe.output());
            if (output.isEmpty()) {
                return ResolveResult.failed(ResolveError.invalidRecipe);
            }
            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder))
                    .output(output);
            XyCraftRuleHelper.addTicks(builder, recipe.ticks());
            return ResolveResult.resolved(builder.build());
        }

        static final class BiomeConstraintExtension implements RecipeSystemExtension<RecipeHolder<AtmosphericVacuumRecipe>> {
            private static final Namespace extId = Namespace.of("xycraft_machines", "atmospheric_biome_constraint");
            private static final Namespace constraintId = Namespace.of("xycraft_machines", "biome_tag");

            @Override
            public Namespace extensionId() {
                return extId;
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.recipeConstraint);
            }

            @Override
            public boolean matches(RecipeHolder<AtmosphericVacuumRecipe> holder) {
                return holder.value().biome() != null;
            }

            @Override
            public @Nullable ConstraintContribution<RecipeHolder<AtmosphericVacuumRecipe>> recipeConstraint(RecipeHolder<AtmosphericVacuumRecipe> holder) {
                return ConstraintContribution.describeOnly(
                    RecipeConstraintDescriptor.deterministic(
                        constraintId,
                        Component.literal("Requires biome tag: #" + holder.value().biome().location())
                    )
                );
            }
        }
    }
}
