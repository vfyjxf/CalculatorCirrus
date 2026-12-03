package dev.vfyjxf.cirrus.api.recipe;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.constraint.RecipeConstraint;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeScreeningHints;
import dev.vfyjxf.cirrus.api.recipe.screening.RecipeUsePolicy;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionContext;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionOrder;
import dev.vfyjxf.cirrus.api.recipe.system.extension.MachinePolicy;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ParseDecision;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import dev.vfyjxf.cirrus.recipe.RecipeApiRegistryBuilder;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeSystemExtensionTest {

    @Test
    void extensionOrderAndBeforeAfterDependenciesSortDeterministically() {
        List<String> events = new ArrayList<>();
        TestRecipeSystem system = new TestRecipeSystem("order", events);
        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(system);
        builder.registerExtension(system, tracingOverride("third", ExtensionOrder.early().after(id("second")), events));
        builder.registerExtension(system, tracingOverride("first", ExtensionOrder.late().before(id("second")), events));
        builder.registerExtension(system, tracingOverride("second", ExtensionOrder.standard(), events));
        builder.registerExtension(system, tracingOverride("fallback_ext", ExtensionOrder.fallback(), events));

        RecipeApiImpl api = new RecipeApiImpl(builder);
        ResolveResult result = api.resolve(ResolveContext.empty(), system, new TestRecipe("unparsed", false));

        assertFalse(result.resolved());
        assertEquals(List.of("first", "second", "third", "system_fallback", "fallback_ext"), events);
    }

    @Test
    void missingDependencyCycleAndTypeMismatchFailFastAtBuild() {
        TestRecipeSystem system = new TestRecipeSystem("validate", new ArrayList<>());

        // Missing required dependency
        RecipeApiRegistryBuilder missingDep = new RecipeApiRegistryBuilder();
        missingDep.registerSystem(system);
        missingDep.registerExtension(
            system,
            tracingOverride("only", ExtensionOrder.standard().after(id("missing")), new ArrayList<>())
        );
        assertThrows(IllegalArgumentException.class, () -> new RecipeApiImpl(missingDep));

        // Dependency cycle
        RecipeApiRegistryBuilder cyclic = new RecipeApiRegistryBuilder();
        cyclic.registerSystem(system);
        cyclic.registerExtension(
            system,
            tracingOverride("a", ExtensionOrder.standard().after(id("b")), new ArrayList<>())
        );
        cyclic.registerExtension(
            system,
            tracingOverride("b", ExtensionOrder.standard().after(id("a")), new ArrayList<>())
        );
        assertThrows(IllegalArgumentException.class, () -> new RecipeApiImpl(cyclic));

        // Incompatible recipeClass
        RecipeApiRegistryBuilder mismatch = new RecipeApiRegistryBuilder();
        mismatch.registerSystem(system);
        RecipeSystemKey<String> wrongKey = RecipeSystemKey.of(system.systemId(), String.class);
        mismatch.registerExtension(wrongKey, new RecipeSystemExtension<>() {
            @Override
            public Namespace extensionId() {
                return id("wrong_type");
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.parseOverride);
            }

            @Override
            public boolean matches(String recipe) {
                return true;
            }
        });
        assertThrows(IllegalArgumentException.class, () -> new RecipeApiImpl(mismatch));
    }

    @Test
    void threePhasePipelineSupportsOverrideRejectionFallbackAndAugmentation() {
        List<String> events = new ArrayList<>();
        TestRecipeSystem system = new TestRecipeSystem("phases", events);
        Namespace tagOverride = Namespace.of("test", "tag/overridden");
        Namespace tagAugmented = Namespace.of("test", "tag/augmented");
        Namespace tagFallback = Namespace.of("test", "tag/fallback");

        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(system);
        builder.registerExtension(system, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("override_ext");
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.parseOverride);
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return "override".equals(recipe.id()) || "reject".equals(recipe.id());
            }

            @Override
            public ParseDecision resolveOverride(ExtensionContext<TestRecipe> ctx, TestRecipe recipe) {
                events.add("override:" + recipe.id());
                if ("reject".equals(recipe.id())) {
                    return ParseDecision.rejected(ResolveError.invalidRecipe, Component.literal("banned"));
                }
                return ParseDecision.resolved(RecipeProjection.builder(ctx.entry(recipe)).tag(tagOverride).build());
            }
        });
        builder.registerExtension(system, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("fallback_ext");
            }

            @Override
            public ExtensionOrder order() {
                return ExtensionOrder.fallback();
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.parseOverride);
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return true;
            }

            @Override
            public ParseDecision resolveOverride(ExtensionContext<TestRecipe> ctx, TestRecipe recipe) {
                events.add("fallback:" + recipe.id());
                return ParseDecision.resolved(RecipeProjection.builder(ctx.entry(recipe)).tag(tagFallback).build());
            }
        });
        builder.registerExtension(system, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("augment_ext");
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.projectionAugment);
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return true;
            }

            @Override
            public RecipeProjection augment(
                ExtensionContext<TestRecipe> ctx,
                TestRecipe recipe,
                RecipeProjection current
            ) {
                events.add("augment:" + recipe.id());
                return current.withTag(tagAugmented);
            }
        });

        RecipeApiImpl api = new RecipeApiImpl(builder);

        // 1. Override wins over system fallback AND still passes through Phase 2 augment
        ResolveResult overridden = api.resolve(ResolveContext.empty(), system, new TestRecipe("override", true));
        assertTrue(overridden.resolved());
        assertNotNull(overridden.projection());
        assertTrue(overridden.projection().tags().has(tagOverride));
        assertTrue(overridden.projection().tags().has(tagAugmented));

        // 2. Rejected terminates immediately without invoking system fallback, fallback parser, or augment
        events.clear();
        ResolveResult rejected = api.resolve(ResolveContext.empty(), system, new TestRecipe("reject", true));
        assertFalse(rejected.resolved());
        assertEquals(ResolveError.invalidRecipe, rejected.error());
        assertEquals(List.of("override:reject"), events);

        // 3. Unresolved by system fallback falls through to fallback parser AND then gets augmented
        events.clear();
        ResolveResult fromFallback = api.resolve(ResolveContext.empty(), system, new TestRecipe("needs_jei", false));
        assertTrue(fromFallback.resolved());
        assertNotNull(fromFallback.projection());
        assertTrue(fromFallback.projection().tags().has(tagFallback));
        assertTrue(fromFallback.projection().tags().has(tagAugmented));
        assertEquals(List.of("system_fallback", "fallback:needs_jei", "augment:needs_jei"), events);
    }

    @Test
    void routingViewFastPathSkipsUnmatchedRecipesAndInterceptsMatchedExtensions() {
        TestRecipeSystem system = new TestRecipeSystem("fast_path", new ArrayList<>());
        RoutingRecipeView customView = new RoutingRecipeView(List.of(), List.of());

        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(system);
        builder.registerExtension(system, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("custom_parse");
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.parseOverride);
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return "custom_view".equals(recipe.id()) || "custom_full".equals(recipe.id());
            }

            @Override
            public @Nullable RoutingRecipeView routingViewOverride(
                ExtensionContext<TestRecipe> ctx,
                TestRecipe recipe
            ) {
                return "custom_view".equals(recipe.id()) ? customView : null;
            }
        });
        builder.registerExtension(system, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("aug_only");
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.projectionAugment);
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return "augmented".equals(recipe.id());
            }
        });

        RecipeApiImpl api = new RecipeApiImpl(builder);

        // Unmatched recipe uses system fast path directly
        RoutingRecipeView plain = api.routingView(ResolveContext.empty(), system, new TestRecipe("plain", true));
        assertSame(system.fastView, plain);

        // Matched override with custom view returns custom view
        RoutingRecipeView overridden = api.routingView(ResolveContext.empty(), system, new TestRecipe("custom_view", true));
        assertSame(customView, overridden);

        // Matched override without view forces null (full 3-phase resolve)
        assertNull(api.routingView(ResolveContext.empty(), system, new TestRecipe("custom_full", true)));

        // Matched augmenter forces null (never bypassed by system.routingView!)
        assertNull(api.routingView(ResolveContext.empty(), system, new TestRecipe("augmented", true)));
    }

    @Test
    void recipeConstraintsMachinePoliciesHintsAndRecipeProviderComposeCleanly() {
        TestRecipeSystem system = new TestRecipeSystem("compose", new ArrayList<>());
        MachineEntry vanillaTable = OfflineContentTypes.machine("minecraft:crafting_table");
        MachineEntry moddedTable = OfflineContentTypes.machine("mod:advanced_table");
        MachineEntry extraTable = OfflineContentTypes.machine("mod:omni_table");
        List<MachineEntry> baseMachines = List.of(vanillaTable, extraTable);

        AtomicInteger c1Calls = new AtomicInteger();
        AtomicInteger c2Calls = new AtomicInteger();
        RecipeConstraintDescriptor desc1 = RecipeConstraintDescriptor.opaque(id("c1"), Component.literal("Tier II"));
        RecipeConstraintDescriptor desc2 = RecipeConstraintDescriptor.deterministic(id("c2"), Component.literal("Stage A"));

        TestRecipe providedRecipe = new TestRecipe("synthetic_bonus", true);

        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(system);
        builder.registerExtension(system, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("ext_a");
            }

            @Override
            public ExtensionOrder order() {
                return ExtensionOrder.early();
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(
                    ExtensionAspect.recipeConstraint,
                    ExtensionAspect.machinePolicy,
                    ExtensionAspect.screeningHints,
                    ExtensionAspect.recipeProvider
                );
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return "constrained".equals(recipe.id());
            }

            @Override
            public ConstraintContribution<TestRecipe> recipeConstraint(TestRecipe recipe) {
                return ConstraintContribution.combine((entry, expect, actual) -> {
                    c1Calls.incrementAndGet();
                    return true;
                }, desc1);
            }

            @Override
            public MachinePolicy machinePolicy(TestRecipe recipe) {
                return MachinePolicy.restrictTo(moddedTable);
            }

            @Override
            public RecipeScreeningHints screeningHints(TestRecipe recipe) {
                return RecipeScreeningHints.builder().discouraged().penalty(120).build();
            }

            @Override
            public Iterable<TestRecipe> additionalRecipes(RecipeSystem<TestRecipe> sys) {
                return List.of(providedRecipe, new TestRecipe("base_only", true));
            }
        });
        builder.registerExtension(system, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("ext_b");
            }

            @Override
            public ExtensionOrder order() {
                return ExtensionOrder.late();
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(
                    ExtensionAspect.recipeConstraint,
                    ExtensionAspect.machinePolicy,
                    ExtensionAspect.screeningHints
                );
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return "constrained".equals(recipe.id());
            }

            @Override
            public ConstraintContribution<TestRecipe> recipeConstraint(TestRecipe recipe) {
                return ConstraintContribution.combine((entry, expect, actual) -> {
                    c2Calls.incrementAndGet();
                    return false;
                }, desc2);
            }

            @Override
            public MachinePolicy machinePolicy(TestRecipe recipe) {
                return MachinePolicy.add(extraTable).andThen(MachinePolicy.preferConvention(extraTable));
            }

            @Override
            public RecipeScreeningHints screeningHints(TestRecipe recipe) {
                return RecipeScreeningHints.builder().targetOnly().penalty(80).build();
            }
        });

        RecipeApiImpl api = new RecipeApiImpl(builder);
        TestRecipe constrained = new TestRecipe("constrained", true);
        TestRecipe plain = new TestRecipe("plain", true);

        // Constraints compose via AND and attach descriptors onto RecipeProjection
        RecipeConstraint<TestRecipe> composed = api.recipeConstraint(system, constrained);
        assertFalse(composed.satisfy(RecipeEntry.of(system, constrained), RecipeContent.empty, ContentStack.empty()));
        assertEquals(1, c1Calls.get());
        assertEquals(1, c2Calls.get());
        assertEquals(List.of(desc1, desc2), api.constraintDescriptors(system, constrained));
        ResolveResult resolved = api.resolve(ResolveContext.empty(), system, constrained);
        assertTrue(resolved.resolved());
        assertNotNull(resolved.projection());
        assertEquals(
            List.of(desc1, desc2),
            resolved.projection().attributes().find(ProjectionKeys.constraintDescriptors)
        );

        // Machine policy restricts & reorders only for matched recipe; unmatched recipe keeps exact base list reference
        assertSame(baseMachines, api.machines(system, plain, baseMachines));
        assertEquals(List.of(extraTable, moddedTable), api.machines(system, constrained, baseMachines));

        // Screening hints merge strictest policy and sum penalties
        RecipeScreeningHints hints = api.routingHints(system, constrained);
        assertEquals(RecipeUsePolicy.targetOnly, hints.usePolicy());
        assertEquals(200, hints.penalty());

        // Recipe provider appends deduplicated synthetic recipes
        List<TestRecipe> all = api.allRecipes(system).toList();
        assertEquals(2, all.size());
        assertTrue(all.stream().anyMatch(r -> "base_only".equals(r.id())));
        assertTrue(all.stream().anyMatch(r -> "synthetic_bonus".equals(r.id())));
    }

    @Test
    void optionalAndTagExtensionsBindSafelyAndActivateOnDynamicSync() {
        Namespace sharedTag = Namespace.of("test", "tag/crafting_like");
        Namespace dynamicId = Namespace.of("test", "dynamic_mod");
        TestRecipeSystem nativeSys = new TestRecipeSystem("native_sys", new ArrayList<>());
        OtherRecipeSystem otherSys = new OtherRecipeSystem("other_sys");

        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(nativeSys);
        builder.registerSystem(otherSys);
        builder.registerSystemTagEntry(sharedTag, nativeSys.systemId());
        builder.registerSystemTagEntry(sharedTag, otherSys.systemId());

        // Tag extension expecting TestRecipe binds to nativeSys and skips incompatible otherSys
        builder.registerTagExtension(sharedTag, TestRecipe.class, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("tag_hint");
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.screeningHints);
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return true;
            }

            @Override
            public RecipeScreeningHints screeningHints(TestRecipe recipe) {
                return RecipeScreeningHints.builder().discouraged().penalty(50).build();
            }
        });

        // Optional extension for not-yet-loaded dynamic system does not throw at build time
        builder.registerOptionalExtension(dynamicId, TestRecipe.class, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("opt_dynamic");
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.screeningHints);
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return true;
            }

            @Override
            public RecipeScreeningHints screeningHints(TestRecipe recipe) {
                return RecipeScreeningHints.builder().lastResort().penalty(250).build();
            }
        });

        RecipeApiImpl previous = (RecipeApiImpl) RecipeApiImpl.instance();
        try {
            RecipeApiImpl initial = new RecipeApiImpl(builder);
            assertEquals(RecipeUsePolicy.discouraged, initial.routingHints(nativeSys, new TestRecipe("x", true)).usePolicy());
            assertTrue(initial.matchingExtensions(otherSys, "str").isEmpty());

            RecipeApiImpl.attach(initial);
            TestRecipeSystem dynamicSys = new TestRecipeSystem("dynamic_mod", new ArrayList<>());
            int added = RecipeApiImpl.syncDynamicSystems(
                Map.of(dynamicId, dynamicSys),
                Map.of(dynamicId, Set.of(sharedTag)),
                Map.of()
            );
            assertEquals(1, added);

            RecipeApi synced = RecipeApi.instance();
            RecipeScreeningHints merged = synced.routingHints(dynamicSys, new TestRecipe("y", true));
            assertEquals(RecipeUsePolicy.lastResort, merged.usePolicy());
            assertEquals(300, merged.penalty());
            assertEquals(2, synced.matchingExtensions(dynamicSys, new TestRecipe("y", true)).size());
        } finally {
            if (previous != null) {
                RecipeApiImpl.attach(previous);
            }
        }
    }

    @Test
    void throwingExtensionIsIsolatedWithoutBreakingResolution() {
        TestRecipeSystem system = new TestRecipeSystem("fault_iso", new ArrayList<>());
        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(system);
        builder.registerExtension(system, new RecipeSystemExtension<TestRecipe>() {
            @Override
            public Namespace extensionId() {
                return id("broken_ext");
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.parseOverride, ExtensionAspect.projectionAugment);
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return true;
            }

            @Override
            public ParseDecision resolveOverride(ExtensionContext<TestRecipe> ctx, TestRecipe recipe) {
                throw new IllegalStateException("boom");
            }

            @Override
            public RecipeProjection augment(
                ExtensionContext<TestRecipe> ctx,
                TestRecipe recipe,
                RecipeProjection current
            ) {
                throw new IllegalStateException("boom augment");
            }
        });

        RecipeApiImpl api = new RecipeApiImpl(builder);
        ResolveResult resolved = api.resolve(ResolveContext.empty(), system, new TestRecipe("ok", true));
        assertTrue(resolved.resolved(), "faulty extension must not prevent fallback resolution");
    }

    private static RecipeSystemExtension<TestRecipe> tracingOverride(
        String name,
        ExtensionOrder order,
        List<String> events
    ) {
        return new RecipeSystemExtension<>() {
            @Override
            public Namespace extensionId() {
                return id(name);
            }

            @Override
            public ExtensionOrder order() {
                return order;
            }

            @Override
            public Set<ExtensionAspect> aspects() {
                return Set.of(ExtensionAspect.parseOverride);
            }

            @Override
            public boolean matches(TestRecipe recipe) {
                return true;
            }

            @Override
            public ParseDecision resolveOverride(ExtensionContext<TestRecipe> context, TestRecipe recipe) {
                events.add(name);
                return ParseDecision.pass();
            }
        };
    }

    private static Namespace id(String path) {
        return Namespace.of("test", path);
    }

    private record TestRecipe(String id, boolean baseResolvable) {}

    private static final class TestRecipeSystem implements RecipeSystem<TestRecipe> {
        private final Namespace sysId;
        private final List<String> events;
        final RoutingRecipeView fastView = new RoutingRecipeView(List.of(), List.of());

        private TestRecipeSystem(String path, List<String> events) {
            this.sysId = Namespace.of("test", path);
            this.events = events;
        }

        @Override
        public Namespace systemId() {
            return sysId;
        }

        @Override
        public Class<?> basicType() {
            return TestRecipe.class;
        }

        @Override
        public @Nullable ResourceLocation getId(TestRecipe recipe) {
            return ResourceLocation.fromNamespaceAndPath("test", recipe.id());
        }

        @Override
        public @Nullable TestRecipe findRecipe(String uniqueId) {
            return new TestRecipe(uniqueId, true);
        }

        @Override
        public @Nullable TestRecipe findRecipe(ResourceLocation registryName) {
            return new TestRecipe(registryName.getPath(), true);
        }

        @Override
        public int hash(TestRecipe recipe) {
            return recipe.id().hashCode();
        }

        @Override
        public boolean sameRecipe(TestRecipe first, TestRecipe second) {
            return Objects.equals(first.id(), second.id());
        }

        @Override
        public ResolveResult resolveFallback(ResolveContext context, TestRecipe recipe) {
            events.add("system_fallback");
            if (!recipe.baseResolvable()) {
                return ResolveResult.unsupported();
            }
            return ResolveResult.resolved(RecipeProjection.builder(this, recipe).build());
        }

        @Override
        public @Nullable RoutingRecipeView routingView(ResolveContext context, TestRecipe recipe) {
            return recipe.baseResolvable() ? fastView : null;
        }

        @Override
        public RichIterable<TestRecipe> allRecipes() {
            return Lists.immutable.of(new TestRecipe("base_only", true));
        }
    }

    private static final class OtherRecipeSystem implements RecipeSystem<String> {
        private final Namespace sysId;

        private OtherRecipeSystem(String path) {
            this.sysId = Namespace.of("test", path);
        }

        @Override
        public Namespace systemId() {
            return sysId;
        }

        @Override
        public Class<?> basicType() {
            return String.class;
        }

        @Override
        public @Nullable ResourceLocation getId(String recipe) {
            return ResourceLocation.fromNamespaceAndPath("test", recipe);
        }

        @Override
        public @Nullable String findRecipe(String uniqueId) {
            return uniqueId;
        }

        @Override
        public @Nullable String findRecipe(ResourceLocation registryName) {
            return registryName.getPath();
        }

        @Override
        public int hash(String recipe) {
            return recipe.hashCode();
        }

        @Override
        public boolean sameRecipe(String r1, String r2) {
            return Objects.equals(r1, r2);
        }

        @Override
        public RichIterable<String> allRecipes() {
            return Lists.immutable.empty();
        }
    }
}
