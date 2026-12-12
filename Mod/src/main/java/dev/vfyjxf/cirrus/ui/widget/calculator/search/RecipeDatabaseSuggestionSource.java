package dev.vfyjxf.cirrus.ui.widget.calculator.search;

import dev.vfyjxf.cirrus.api.recipe.database.RecipeDatabaseIndex;
import dev.vfyjxf.cirrus.api.recipe.search.CirrusSearchFields;
import dev.vfyjxf.cirrus.api.search.SearchExpression;
import dev.vfyjxf.cirrus.api.search.SearchField;
import dev.vfyjxf.cirrus.api.search.SearchParseException;
import dev.vfyjxf.cirrus.api.search.SearchSuggestionValue;
import dev.vfyjxf.cirrus.api.search.SearchTexts;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class RecipeDatabaseSuggestionSource implements SearchSuggestionSource {
    private static final Pattern numericCandidatePattern = Pattern.compile("[+-]?\\d+(?:\\.\\d+)?(?:\\s.*|[xX*])?");
    private static final List<SearchField> generalSuggestionFields = List.of(
        CirrusSearchFields.out,
        CirrusSearchFields.name,
        CirrusSearchFields.id,
        CirrusSearchFields.in,
        CirrusSearchFields.cat,
        CirrusSearchFields.mod,
        CirrusSearchFields.tag,
        CirrusSearchFields.db,
        CirrusSearchFields.system
    );

    private final RecipeDatabaseIndex index;
    private @Nullable String cachedPrefixQuery;
    private int @Nullable [] cachedPrefixIds;

    public RecipeDatabaseSuggestionSource(RecipeDatabaseIndex index) {
        this.index = index == null ? RecipeDatabaseIndex.ofRecords(List.of()) : index;
    }

    @Override
    public List<SearchSuggestion> suggest(String query, int cursor, int limit) {
        String input = query == null ? "" : query;
        int max = Math.max(0, limit);
        if (max == 0) {
            return List.of();
        }
        ArrayList<SearchSuggestion> out = new ArrayList<>(SearchSuggestions.suggestSyntax(input, cursor, max));
        Token token = tokenAt(input, cursor);
        Context context = context(input, token);
        int @Nullable [] filteredIds = resolveFilteredIds(input, token);
        if (isAmountModifierToken(token.body())) {
            SearchField amountField = previousContentField(input, token.start());
            if (amountField != null) {
                addStandaloneAmountValues(out, filteredIds, token, amountField, max * 3);
            }
        } else if (context.field() != null) {
            addFieldValues(out, filteredIds, input, token, context.field(), max * 3);
        } else if (isPrefixToken(token.body())) {
            SearchField field = CirrusSearchFields.set.byJeiPrefix(token.body().charAt(0));
            if (field != null) {
                addPrefixValues(out, filteredIds, token, field, max * 3);
            }
        } else if (!token.text().isBlank()) {
            addGeneralValues(out, filteredIds, token, max * 3);
        }
        String prefix = token.valuePrefix().toLowerCase(Locale.ROOT);
        boolean normalTextQuery = context.field() == null
                && !isPrefixToken(token.body())
                && !isAmountModifierToken(token.body())
                && !token.body().isBlank();
        if (!token.body().isBlank()) {
            out.sort(
                Comparator.comparingInt((SearchSuggestion suggestion) -> rank(suggestion, prefix, normalTextQuery))
                        .thenComparing(Comparator.comparingInt(SearchSuggestion::count).reversed())
                        .thenComparingInt(suggestion -> SearchSuggestions.syntaxOrder(suggestion.replacement()))
                        .thenComparing(SearchSuggestion::token)
            );
        }
        return out.stream().distinct().limit(max).toList();
    }

    /**
     * Resolves matching recipe ids for the completed query clauses before {@code token.start()}
     * without rebuilding a filtered {@link RecipeDatabaseIndex}. Returns {@code null} when there
     * is no active prior filter (meaning the full base index should be queried directly).
     */
    private int @Nullable [] resolveFilteredIds(String input, Token token) {
        String completed = completedQueryBefore(input, token.start());
        if (completed.isBlank()) {
            return null;
        }
        if (completed.equals(cachedPrefixQuery)) {
            return cachedPrefixIds;
        }
        SearchExpression expression;
        try {
            expression = CirrusSearchFields.parser().parse(completed);
        } catch (SearchParseException ignored) {
            return null;
        }
        if (expression instanceof SearchExpression.All) {
            return null;
        }
        int[] ids = index.matchingRecipeIds(expression);
        cachedPrefixQuery = completed;
        cachedPrefixIds = ids;
        return ids;
    }

    private void addFieldValues(
        ArrayList<SearchSuggestion> out,
        int @Nullable [] filteredIds,
        String input,
        Token token,
        SearchField field,
        int limit
    ) {
        String fieldPrefix = input.substring(token.start(), token.valueStart());
        String valuePrefix = token.valuePrefix().toLowerCase(Locale.ROOT);
        List<String> candidates = filteredIds == null
                ? index.textCandidates(field, limit * 2)
                : index.textCandidatesForIds(field, filteredIds, limit * 2);
        for (String value : candidates) {
            if (isContentField(field) && isNumericTextCandidate(value)) {
                continue;
            }
            if (valuePrefix.isEmpty() || SearchTexts.contains(value.toLowerCase(Locale.ROOT), valuePrefix)) {
                out.add(new SearchSuggestion(fieldPrefix + value, fieldPrefix + value, token.start(), token.end()));
                if (out.size() >= limit) {
                    return;
                }
            }
        }
        if (valuePrefix.length() >= 2 || !valuePrefix.isEmpty() && !SearchTexts.accelerated() && out.size() < limit) {
            List<SearchSuggestionValue> tokenMatches = filteredIds == null
                    ? index.tokenSuggestions(field, valuePrefix, limit)
                    : index.tokenSuggestionsForIds(List.of(field), filteredIds, valuePrefix, limit);
            for (SearchSuggestionValue value : tokenMatches) {
                if (isNumericTextCandidate(value.value()) || containsToken(out, value.value())) {
                    continue;
                }
                out.add(
                    new SearchSuggestion(
                        fieldPrefix + value.value(),
                        fieldPrefix + value.value(),
                        token.start(),
                        token.end(),
                        value.count()
                    )
                );
            }
        }
    }

    private static boolean containsToken(List<SearchSuggestion> suggestions, String token) {
        for (SearchSuggestion suggestion : suggestions) {
            if (suggestion.token().equals(token) || suggestion.token().endsWith(":" + token)) {
                return true;
            }
        }
        return false;
    }

    private void addPrefixValues(
        ArrayList<SearchSuggestion> out,
        int @Nullable [] filteredIds,
        Token token,
        SearchField field,
        int limit
    ) {
        String prefix = token.leading() + token.body().substring(0, 1);
        String valuePrefix = token.body().substring(1).toLowerCase(Locale.ROOT);
        List<String> candidates = filteredIds == null
                ? index.textCandidates(field, limit)
                : index.textCandidatesForIds(field, filteredIds, limit);
        for (String value : candidates) {
            if (valuePrefix.isEmpty() || SearchTexts.contains(value.toLowerCase(Locale.ROOT), valuePrefix)) {
                out.add(new SearchSuggestion(prefix + value, prefix + value, token.start(), token.end()));
            }
        }
    }

    private void addGeneralValues(
        ArrayList<SearchSuggestion> out,
        int @Nullable [] filteredIds,
        Token token,
        int limit
    ) {
        String valuePrefix = token.body().toLowerCase(Locale.ROOT);
        int perFieldLimit = Math.max(4, limit);
        Map<SearchField, List<String>> values = filteredIds == null
                ? index.textCandidateMap(perFieldLimit)
                : index.textCandidateMapForIds(generalSuggestionFields, filteredIds, perFieldLimit);
        for (SearchField field : generalSuggestionFields) {
            for (String value : values.getOrDefault(field, List.of())) {
                if (isContentField(field) && isNumericTextCandidate(value)) {
                    continue;
                }
                if (SearchTexts.contains(value.toLowerCase(Locale.ROOT), valuePrefix)) {
                    String replacement = token.leading() + value;
                    out.add(new SearchSuggestion(replacement, replacement, token.start(), token.end()));
                }
            }
        }
        if (valuePrefix.length() >= 2 || !valuePrefix.isEmpty() && !SearchTexts.accelerated() && out.size() < limit) {
            List<SearchSuggestionValue> tokenMatches = filteredIds == null
                    ? index.tokenSuggestions(valuePrefix, limit)
                    : index.tokenSuggestionsForIds(filteredIds, valuePrefix, limit);
            for (SearchSuggestionValue value : tokenMatches) {
                if (isNumericTextCandidate(value.value()) || containsToken(out, value.value())) {
                    continue;
                }
                String replacement = token.leading() + value.value();
                out.add(new SearchSuggestion(replacement, replacement, token.start(), token.end(), value.count()));
            }
        }
    }

    private void addStandaloneAmountValues(
        ArrayList<SearchSuggestion> out,
        int @Nullable [] filteredIds,
        Token token,
        SearchField field,
        int limit
    ) {
        AmountPrefix amount = amountPrefix(token.body());
        List<String> candidates = filteredIds == null
                ? index.numberCandidates(field, limit)
                : index.numberCandidatesForIds(field, filteredIds, limit);
        for (String value : candidates) {
            if (!amount.numberPrefix().isEmpty() && !value.startsWith(amount.numberPrefix())) {
                continue;
            }
            String replacement = token.leading() + "* " + amount.operator() + value;
            out.add(new SearchSuggestion(replacement, replacement, token.start(), token.end()));
        }
    }

    private static String completedQueryBefore(String input, int tokenStart) {
        int end = Math.max(0, Math.min(tokenStart, input.length()));
        String completed = input.substring(0, end).stripTrailing();
        while (endsWithExplicitAnd(completed)) {
            completed = completed.substring(0, trailingTokenStart(completed)).stripTrailing();
        }
        return completed;
    }

    private static boolean endsWithExplicitAnd(String input) {
        if (input.isBlank()) {
            return false;
        }
        String token = input.substring(trailingTokenStart(input)).toLowerCase(Locale.ROOT);
        return token.equals("and") || token.equals("&");
    }

    private static int trailingTokenStart(String input) {
        int start = input.length();
        while (start > 0 && !Character.isWhitespace(input.charAt(start - 1)) && input.charAt(start - 1) != '(') {
            start--;
        }
        return start;
    }

    private static Context context(String input, Token token) {
        String body = token.body();
        int colon = body.indexOf(':');
        if (colon > 0) {
            String alias = body.substring(0, colon);
            if (CirrusSearchFields.set.isKnownAlias(alias)) {
                return new Context(CirrusSearchFields.set.byAlias(alias));
            }
        }
        if (body.length() > 1) {
            SearchField prefixed = CirrusSearchFields.set.byJeiPrefix(body.charAt(0));
            if (prefixed != null) {
                return new Context(prefixed);
            }
        }
        return new Context(null);
    }

    private static boolean isPrefixToken(String text) {
        return text != null && !text.isBlank() && CirrusSearchFields.set.byJeiPrefix(text.charAt(0)) != null;
    }

    private static boolean isAmountModifierToken(String text) {
        return text != null && text.startsWith("*");
    }

    private static AmountPrefix amountPrefix(String raw) {
        String suffix = raw == null || raw.isEmpty() ? "" : raw.substring(1).trim();
        for (String operator : List.of(">=", "<=", ">", "<", "=")) {
            if (suffix.startsWith(operator)) {
                return new AmountPrefix(operator, suffix.substring(operator.length()));
            }
        }
        return new AmountPrefix("", suffix);
    }

    private static @Nullable SearchField previousContentField(String input, int tokenStart) {
        Token previous = previousToken(input, tokenStart);
        if (previous == null) {
            return null;
        }
        SearchField field = context(input, previous).field();
        if (isContentField(field)) {
            return field;
        }
        return field == null && isPlainContentToken(previous.body()) ? CirrusSearchFields.contains : null;
    }

    private static boolean isPlainContentToken(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '>' || c == '<' || c == '=' || c == '~' || c == '!') {
                return false;
            }
        }
        int colon = body.indexOf(':');
        return colon <= 0 || !CirrusSearchFields.set.isKnownAlias(body.substring(0, colon));
    }

    private static @Nullable Token previousToken(String input, int tokenStart) {
        int end = Math.max(0, Math.min(tokenStart, input.length()));
        while (end > 0 && Character.isWhitespace(input.charAt(end - 1))) {
            end--;
        }
        if (end <= 0) {
            return null;
        }
        int start = end;
        while (start > 0 && !Character.isWhitespace(input.charAt(start - 1)) && input.charAt(start - 1) != '(') {
            start--;
        }
        return tokenAt(input, end);
    }

    private static boolean isContentField(@Nullable SearchField field) {
        if (field == null) {
            return false;
        }
        return field.contentChannel();
    }

    private static boolean isNumericTextCandidate(String value) {
        return value != null && numericCandidatePattern.matcher(value.trim()).matches();
    }

    private static int rank(SearchSuggestion suggestion, String prefix, boolean normalTextQuery) {
        String replacement = suggestion.replacement().toLowerCase(Locale.ROOT);
        boolean isSyntax = suggestion.description() != null;
        if (normalTextQuery) {
            if (!isSyntax) {
                if (!prefix.isEmpty() && replacement.equals(prefix)) {
                    return 0;
                }
                if (!prefix.isEmpty() && replacement.startsWith(prefix)) {
                    return 1;
                }
                return 2;
            }
            if (!prefix.isEmpty() && replacement.startsWith(prefix)) {
                return 3;
            }
            return 4;
        }
        if (!prefix.isEmpty() && replacement.equals(prefix)) {
            return 0;
        }
        if (!prefix.isEmpty() && replacement.startsWith(prefix)) {
            return 1;
        }
        if (replacement.endsWith(":")) {
            return 2;
        }
        return 3;
    }

    private static Token tokenAt(String input, int cursor) {
        int clamped = Math.max(0, Math.min(cursor, input.length()));
        int start = clamped;
        while (start > 0 && !Character.isWhitespace(input.charAt(start - 1)) && input.charAt(start - 1) != '(') {
            start--;
        }
        int end = clamped;
        while (end < input.length() && !Character.isWhitespace(input.charAt(end)) && input.charAt(end) != ')') {
            end++;
        }
        String text = input.substring(start, end);
        int negationLength = (text.startsWith("-") || text.startsWith("!")) ? 1 : 0;
        String body = text.substring(Math.min(negationLength, text.length()));
        int valueStart = start + negationLength;
        int colon = body.indexOf(':');
        if (colon >= 0) {
            valueStart = start + negationLength + colon + 1;
        } else if (isPrefixToken(body)) {
            valueStart = start + negationLength + 1;
        }
        return new Token(start, end, text, negationLength, Math.min(end, valueStart));
    }

    private record Context(@Nullable SearchField field) {}

    private record AmountPrefix(String operator, String numberPrefix) {}

    private record Token(int start, int end, String text, int negationLength, int valueStart) {
        String leading() {
            return text.substring(0, Math.min(negationLength, text.length()));
        }

        String body() {
            return text.substring(Math.min(negationLength, text.length()));
        }

        String valuePrefix() {
            return text.substring(Math.max(0, Math.min(text.length(), valueStart - start)));
        }
    }
}
