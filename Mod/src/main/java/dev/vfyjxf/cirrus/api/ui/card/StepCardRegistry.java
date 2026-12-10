package dev.vfyjxf.cirrus.api.ui.card;

import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.register.StepCardRegister;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Runtime Growing API registry for composable DAG step cards and inspector extension panels.
 *
 * <p>Populated from {@link dev.vfyjxf.cirrus.api.plugin.ClientCirrusPlugin#registerStepCard} and
 * directly queryable by Cirrus workbench widgets and external mods via {@link #instance()}.
 */
public final class StepCardRegistry {

    public static final Namespace builtinAdvisoryExtensionId = CirrusNamespaces.ofMod("card/advisory");
    public static final Namespace builtinSwissBentoBodyId = CirrusNamespaces.ofMod("card/swiss_bento_body");

    private static volatile StepCardRegistry instance = createBuiltinDefault();

    public record RegisteredEntry<T>(Namespace id, int priority, StepCardPredicate filter, T value) {
        public RegisteredEntry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(filter, "filter");
            Objects.requireNonNull(value, "value");
        }
    }

    public record ComposedCard(
        CardBodyLayoutProvider bodyProvider,
        CardBodyLayoutProvider.BodyMetrics bodyMetrics,
        List<CardExtensionTile> extensions,
        List<CardSpineBadge> spineBadges,
        @Nullable CardMacroRenderer macroRenderer
    ) {
        public ComposedCard {
            Objects.requireNonNull(bodyProvider, "bodyProvider");
            Objects.requireNonNull(bodyMetrics, "bodyMetrics");
            extensions = extensions == null ? List.of() : List.copyOf(extensions);
            spineBadges = spineBadges == null ? List.of() : List.copyOf(spineBadges);
        }

        public boolean hasExtensions() {
            return !extensions.isEmpty();
        }
    }

    private final List<RegisteredEntry<CardExtensionContributor>> extensionContributors;
    private final List<RegisteredEntry<CardBodyLayoutProvider>> bodyProviders;
    private final List<RegisteredEntry<CardMacroRenderer>> macroRenderers;
    private final List<RegisteredEntry<CardSpineContributor>> spineContributors;

    private StepCardRegistry(
        List<RegisteredEntry<CardExtensionContributor>> extensionContributors,
        List<RegisteredEntry<CardBodyLayoutProvider>> bodyProviders,
        List<RegisteredEntry<CardMacroRenderer>> macroRenderers,
        List<RegisteredEntry<CardSpineContributor>> spineContributors
    ) {
        this.extensionContributors = List.copyOf(extensionContributors);
        this.bodyProviders = List.copyOf(bodyProviders);
        this.macroRenderers = List.copyOf(macroRenderers);
        this.spineContributors = List.copyOf(spineContributors);
    }

    public static StepCardRegistry instance() {
        return instance;
    }

    public static void attach(StepCardRegistry registry) {
        instance = Objects.requireNonNull(registry, "registry");
    }

    public static Builder builder() {
        return new Builder();
    }

    public static StepCardRegistry createBuiltinDefault() {
        Builder builder = builder();
        registerBuiltinDefaults(builder);
        return builder.build();
    }

    public static void registerBuiltinDefaults(StepCardRegister register) {
        Objects.requireNonNull(register, "register");
        register.registerBodyLayout(
            builtinSwissBentoBodyId,
            -1000,
            StepCardPredicate.craftSteps(),
            SwissBentoBodyLayout.instance
        );
        register.registerExtension(
            builtinAdvisoryExtensionId,
            100,
            StepCardPredicate.hasAdvisory(),
            (ctx, out) -> {
                RecipeAdvisory advisory = ctx.advisory();
                if (advisory == RecipeAdvisory.none) {
                    return;
                }
                boolean severe = advisory == RecipeAdvisory.lastResort;
                int accent = severe ? 0xFFF43F5E : 0xFFF59E0B;
                String label = humanizeEnum(advisory.name());
                out.add(
                    CardExtensionTile.IconChipTile.of(
                        builtinAdvisoryExtensionId,
                        "!",
                        Component.literal(label),
                        Component.literal(severe ? "Last resort" : "Discouraged"),
                        accent
                    )
                );
            }
        );
    }

    public ComposedCard compose(StepCardContext context) {
        Objects.requireNonNull(context, "context");
        CardBodyLayoutProvider provider = resolveBodyProvider(context);
        CardBodyLayoutProvider.BodyMetrics metrics = provider.measure(context);
        List<CardExtensionTile> extensions = resolveExtensions(context);
        List<CardSpineBadge> spineBadges = resolveSpineBadges(context);
        CardMacroRenderer macroRenderer = resolveMacroRenderer(context);
        return new ComposedCard(provider, metrics, extensions, spineBadges, macroRenderer);
    }

    public CardBodyLayoutProvider resolveBodyProvider(StepCardContext context) {
        Objects.requireNonNull(context, "context");
        for (RegisteredEntry<CardBodyLayoutProvider> entry : bodyProviders) {
            if (entry.filter().test(context)) {
                return entry.value();
            }
        }
        return SwissBentoBodyLayout.instance;
    }

    public CardBodyLayoutProvider.BodyMetrics measureBody(StepCardContext context) {
        return resolveBodyProvider(context).measure(context);
    }

    public List<CardExtensionTile> resolveExtensions(StepCardContext context) {
        Objects.requireNonNull(context, "context");
        if (extensionContributors.isEmpty()) {
            return List.of();
        }
        ArrayList<CardExtensionTile> out = new ArrayList<>();
        for (RegisteredEntry<CardExtensionContributor> entry : extensionContributors) {
            if (entry.filter().test(context)) {
                entry.value().contribute(context, out);
            }
        }
        return out.isEmpty() ? List.of() : List.copyOf(out);
    }

    public List<CardSpineBadge> resolveSpineBadges(StepCardContext context) {
        Objects.requireNonNull(context, "context");
        if (spineContributors.isEmpty()) {
            return List.of();
        }
        ArrayList<CardSpineBadge> out = new ArrayList<>();
        for (RegisteredEntry<CardSpineContributor> entry : spineContributors) {
            if (entry.filter().test(context)) {
                entry.value().contribute(context, out);
            }
        }
        return out.isEmpty() ? List.of() : List.copyOf(out);
    }

    public @Nullable CardMacroRenderer resolveMacroRenderer(StepCardContext context) {
        Objects.requireNonNull(context, "context");
        for (RegisteredEntry<CardMacroRenderer> entry : macroRenderers) {
            if (entry.filter().test(context)) {
                return entry.value();
            }
        }
        return null;
    }

    public int extensionContributorCount() {
        return extensionContributors.size();
    }

    public int bodyProviderCount() {
        return bodyProviders.size();
    }

    private static String humanizeEnum(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 4);
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (i == 0) {
                sb.append(Character.toUpperCase(ch));
            } else if (Character.isUpperCase(ch)) {
                sb.append(' ').append(ch);
            } else if (ch == '_') {
                sb.append(' ');
            } else {
                sb.append(ch);
            }
        }
        return sb.toString().trim();
    }

    public static final class Builder implements StepCardRegister {

        private final LinkedHashMap<Namespace, RegisteredEntry<CardExtensionContributor>> extensions = new LinkedHashMap<>();
        private final LinkedHashMap<Namespace, RegisteredEntry<CardBodyLayoutProvider>> bodies = new LinkedHashMap<>();
        private final LinkedHashMap<Namespace, RegisteredEntry<CardMacroRenderer>> macros = new LinkedHashMap<>();
        private final LinkedHashMap<Namespace, RegisteredEntry<CardSpineContributor>> spines = new LinkedHashMap<>();

        private Builder() {}

        @Override
        public void registerExtension(
            Namespace id,
            int priority,
            StepCardPredicate filter,
            CardExtensionContributor contributor
        ) {
            extensions.put(
                Objects.requireNonNull(id, "id"),
                new RegisteredEntry<>(id, priority, filter, contributor)
            );
        }

        @Override
        public void registerBodyLayout(
            Namespace id,
            int priority,
            StepCardPredicate filter,
            CardBodyLayoutProvider provider
        ) {
            bodies.put(
                Objects.requireNonNull(id, "id"),
                new RegisteredEntry<>(id, priority, filter, provider)
            );
        }

        @Override
        public void registerMacroRenderer(
            Namespace id,
            int priority,
            StepCardPredicate filter,
            CardMacroRenderer renderer
        ) {
            macros.put(
                Objects.requireNonNull(id, "id"),
                new RegisteredEntry<>(id, priority, filter, renderer)
            );
        }

        @Override
        public void registerSpineContributor(
            Namespace id,
            int priority,
            StepCardPredicate filter,
            CardSpineContributor contributor
        ) {
            spines.put(
                Objects.requireNonNull(id, "id"),
                new RegisteredEntry<>(id, priority, filter, contributor)
            );
        }

        public StepCardRegistry build() {
            Comparator<RegisteredEntry<?>> order = Comparator
                    .<RegisteredEntry<?>>comparingInt(RegisteredEntry::priority)
                    .reversed()
                    .thenComparing(e -> e.id().toString().toLowerCase(Locale.ROOT));
            List<RegisteredEntry<CardExtensionContributor>> extList = new ArrayList<>(extensions.values());
            extList.sort(order);
            List<RegisteredEntry<CardBodyLayoutProvider>> bodyList = new ArrayList<>(bodies.values());
            bodyList.sort(order);
            List<RegisteredEntry<CardMacroRenderer>> macroList = new ArrayList<>(macros.values());
            macroList.sort(order);
            List<RegisteredEntry<CardSpineContributor>> spineList = new ArrayList<>(spines.values());
            spineList.sort(order);
            return new StepCardRegistry(extList, bodyList, macroList, spineList);
        }
    }
}
