package dev.vfyjxf.cirrus.production.decision;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.production.session.DecisionAction;

import java.util.List;
import java.util.Objects;

/**
 * High-leverage, counterfactual-annotated strategic decision surfaced by Decision Engine v2.
 *
 * <p>Unifies both hard-blocking handoffs (rolled-up root-cause clusters, wormhole gates, world
 * domain gates) and non-blocking advisory forks (foreign-ecosystem route forks, base-supply
 * truncation suggestions, Pareto intent pivots) under one VoI-ranked, auditable contract.
 */
public record StrategicDecision(
    String decisionId,
    HandoffTier tier,
    DecisionCategory category,
    String title,
    String rationale,
    double voiScore,
    List<StackKey> subjectResources,
    List<DecisionChoice> choices
) {

    public enum HandoffTier {
        /** Plan cannot safely execute without resolving this boundary or risk gate. */
        hardBlocking,
        /** Plan is already executable; choice offers a high-leverage alternative or base-context upgrade. */
        softAdvisory
    }

    public enum DecisionCategory {
        blockerCluster,
        wormholeGate,
        worldDomainGate,
        routeFork,
        baseSupplySuggestion,
        intentPivot
    }

    public record CounterfactualImpact(
        boolean feasible,
        int stepDelta,
        int newMachineDelta,
        int foreignEcosystemDelta,
        double objectiveDelta,
        int unblockedItems,
        String summaryTag
    ) {
        public CounterfactualImpact {
            Objects.requireNonNull(summaryTag, "summaryTag");
        }

        public static CounterfactualImpact unblocking(int count, String tag) {
            return new CounterfactualImpact(true, 0, 0, 0, 0.0, count, tag);
        }

        public static CounterfactualImpact deadEnd(String tag) {
            return new CounterfactualImpact(false, 0, 0, 0, Double.POSITIVE_INFINITY, 0, tag);
        }
    }

    public record DecisionChoice(
        String choiceId,
        String label,
        DecisionAction action,
        CounterfactualImpact impact,
        boolean recommended
    ) {
        public DecisionChoice {
            Objects.requireNonNull(choiceId, "choiceId");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(impact, "impact");
        }
    }

    public StrategicDecision {
        Objects.requireNonNull(decisionId, "decisionId");
        Objects.requireNonNull(tier, "tier");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(rationale, "rationale");
        Objects.requireNonNull(subjectResources, "subjectResources");
        Objects.requireNonNull(choices, "choices");
        subjectResources = List.copyOf(subjectResources);
        choices = List.copyOf(choices);
    }
}
