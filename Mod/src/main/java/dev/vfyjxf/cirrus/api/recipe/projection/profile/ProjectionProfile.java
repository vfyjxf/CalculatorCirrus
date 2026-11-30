package dev.vfyjxf.cirrus.api.recipe.projection.profile;

import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionPlugin;
import dev.vfyjxf.cirrus.api.recipe.projection.context.BooleanProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ChoiceProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.LongProjectionContextOption;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextChoice;
import dev.vfyjxf.cirrus.api.recipe.projection.context.ProjectionContextOption;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.util.Checks;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable named configuration snapshot of {@link ProjectionPlugin} toggles and
 * {@link ProjectionContextOption} parameter values.
 *
 * <p>Profiles can be persisted via {@link ProjectionProfileStore}, selected as the global default
 * for DAG planning, or bound to specific recipe systems / individual recipes so different
 * projection variants are applied automatically during catalog compilation.
 */
public record ProjectionProfile(
    String id,
    String name,
    Map<Namespace, Boolean> pluginEnabled,
    Map<Namespace, String> optionValues
) {
    public static final String defaultId = "default";
    public static final String defaultName = "Default";

    public ProjectionProfile {
        Checks.checkNotNull(id, "id");
        Checks.checkArgument(!id.isBlank(), "ProjectionProfile id cannot be blank");
        name = (name == null || name.isBlank()) ? id : name.trim();
        pluginEnabled = pluginEnabled == null || pluginEnabled.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(pluginEnabled));
        optionValues = optionValues == null || optionValues.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(optionValues));
    }

    public static ProjectionProfile defaults() {
        return new ProjectionProfile(defaultId, defaultName, Map.of(), Map.of());
    }

    public boolean isDefault() {
        return defaultId.equals(id);
    }

    public ProjectionProfile withName(String nextName) {
        return new ProjectionProfile(id, nextName, pluginEnabled, optionValues);
    }

    public ProjectionProfile withPluginEnabled(Namespace pluginId, boolean enabled) {
        Checks.checkNotNull(pluginId, "pluginId");
        Map<Namespace, Boolean> next = new LinkedHashMap<>(pluginEnabled);
        next.put(pluginId, enabled);
        return new ProjectionProfile(id, name, next, optionValues);
    }

    public ProjectionProfile withOptionValue(Namespace optionId, @Nullable Object value) {
        Checks.checkNotNull(optionId, "optionId");
        Map<Namespace, String> next = new LinkedHashMap<>(optionValues);
        if (value == null) {
            next.remove(optionId);
        } else {
            next.put(optionId, String.valueOf(value));
        }
        return new ProjectionProfile(id, name, pluginEnabled, next);
    }

    public boolean isPluginEnabled(ProjectionPlugin plugin) {
        Boolean configured = pluginEnabled.get(plugin.id());
        return configured != null ? configured : plugin.enabledKey().defaultValue();
    }

    public <T> T resolveOptionValue(ProjectionContextOption<T> option) {
        String raw = optionValues.get(option.id());
        if (raw == null) {
            return option.defaultValue();
        }
        return parseAndNormalize(option, raw);
    }

    /**
     * Populates a fresh child {@link ExecutionContext} from {@code base} with this profile's
     * plugin toggles and normalized context option values.
     */
    public ExecutionContext applyTo(
        ExecutionContext base,
        Collection<ProjectionPlugin> plugins,
        Collection<ProjectionContextOption<?>> options
    ) {
        Checks.checkNotNull(base, "base");
        ExecutionContext ctx = base.child();
        if (plugins != null) {
            for (ProjectionPlugin plugin : plugins) {
                if (plugin != null) {
                    ctx.set(plugin.enabledKey(), isPluginEnabled(plugin));
                }
            }
        }
        if (options != null) {
            for (ProjectionContextOption<?> option : options) {
                if (option != null) {
                    applyOption(ctx, option);
                }
            }
        }
        return ctx;
    }

    private <T> void applyOption(ExecutionContext ctx, ProjectionContextOption<T> option) {
        ctx.set(option.key(), resolveOptionValue(option));
    }

    @SuppressWarnings("unchecked")
    public static <T> T parseAndNormalize(ProjectionContextOption<T> option, @Nullable String raw) {
        if (raw == null) {
            return option.defaultValue();
        }
        if (option instanceof BooleanProjectionContextOption boolOpt) {
            Boolean parsed = Boolean.parseBoolean(raw.trim());
            return (T) boolOpt.normalize(parsed);
        }
        if (option instanceof LongProjectionContextOption longOpt) {
            try {
                Long parsed = Long.parseLong(raw.trim());
                return (T) longOpt.normalize(parsed);
            } catch (NumberFormatException ignored) {
                return option.defaultValue();
            }
        }
        if (option instanceof ChoiceProjectionContextOption<?> choiceOpt) {
            for (ProjectionContextChoice<?> choice : choiceOpt.choices()) {
                if (raw.equals(String.valueOf(choice.value()))) {
                    return (T) ((ChoiceProjectionContextOption<Object>) choiceOpt).normalize(choice.value());
                }
            }
            return option.defaultValue();
        }
        return option.normalize(raw);
    }
}
