package dae.pc.voters.security;

import dae.pc.voters.service.BadRequestException;

import java.util.*;
import java.util.function.Function;

/**
 * A user's roles in each scope, parsed from their context, see db/users.sql:
 * <pre>
 * {"scopes": {
 *     "voters": {"national": "READ", "constituencies": [{"id": 12, "role": "ADMIN"}, {"id": 14, "role": [2, 3]}]},
 *     "users": {"national": ["ADMIN", "GRANT", "REVOKE"]}
 * }}
 * </pre>
 * A role is a role's id or name, or a list of them. "national" applies to every constituency not in the
 * "constituencies" list, an entry in the list overrides it for that constituency. Both are optional. "scopes", and a
 * scope's value, may also be a list of objects, which are merged, as in docs/spec/design.md's example.
 *
 * @param scopes each scope's grants, by scope name
 */
public record Grants(Map<String, ScopeGrant> scopes) {

    public static final Grants NONE = new Grants(Map.of());

    /**
     * A user's roles in a scope.
     *
     * @param national       the role ids that apply to every constituency not in constituencies
     * @param constituencies the role ids for each constituency id
     */
    public record ScopeGrant(Set<Integer> national, Map<Integer, Set<Integer>> constituencies) {

        public static final ScopeGrant NONE = new ScopeGrant(Set.of(), Map.of());
    }

    public ScopeGrant scope(String name) {
        return scopes.getOrDefault(name, ScopeGrant.NONE);
    }

    /**
     * Parses a context, a BadRequestException if it is not valid.
     *
     * @param roleId the id of a role given by id or name, null if there is no such role
     */
    public static Grants parse(Map<String, Object> context, Function<Object, Integer> roleId) {
        if (context == null || context.get("scopes") == null) {
            return NONE;
        }
        Map<String, ScopeGrant> scopes = new LinkedHashMap<>();
        merge(context.get("scopes"), "scopes").forEach((name, value) -> {
            Map<String, Object> scope = merge(value, "scope " + name);
            Set<Integer> national = roles(scope.get("national"), roleId, name);
            Map<Integer, Set<Integer>> constituencies = new LinkedHashMap<>();
            Object list = scope.get("constituencies");
            if (list != null && !(list instanceof List<?>)) {
                throw new BadRequestException("The " + name + " scope's constituencies must be a list");
            }
            for (Object entry : list != null ? (List<?>) list : List.of()) {
                if (!(entry instanceof Map<?, ?> map) || !(map.get("id") instanceof Number id)) {
                    throw new BadRequestException("The " + name + " scope's constituencies must be {\"id\": <constituency id>, \"role\": <role>}");
                }
                constituencies.merge(id.intValue(), roles(map.get("role"), roleId, name), (a, b) -> {
                    Set<Integer> both = new LinkedHashSet<>(a);
                    both.addAll(b);
                    return both;
                });
            }
            for (String key : scope.keySet()) {
                if (!key.equals("national") && !key.equals("constituencies")) {
                    throw new BadRequestException("Unknown field " + key + " in the " + name + " scope, expected national or constituencies");
                }
            }
            scopes.put(name, new ScopeGrant(national, constituencies));
        });
        return new Grants(scopes);
    }

    /**
     * An object, or a list of objects merged into one.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> merge(Object value, String what) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        if (value instanceof List<?> list) {
            Map<String, Object> merged = new LinkedHashMap<>();
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    throw new BadRequestException("The context's " + what + " must be an object or a list of objects");
                }
                merged.putAll((Map<String, Object>) map);
            }
            return merged;
        }
        throw new BadRequestException("The context's " + what + " must be an object or a list of objects");
    }

    private static Set<Integer> roles(Object value, Function<Object, Integer> roleId, String scope) {
        if (value == null) {
            return Set.of();
        }
        Set<Integer> ids = new LinkedHashSet<>();
        for (Object role : value instanceof List<?> list ? list : List.of(value)) {
            Integer id = role instanceof Number || role instanceof String ? roleId.apply(role) : null;
            if (id == null) {
                throw new BadRequestException("Unknown role " + role + " in the " + scope + " scope");
            }
            ids.add(id);
        }
        return ids;
    }

    /**
     * The context for these grants, with the roles by id, in the form parse reads.
     */
    public Map<String, Object> toContext() {
        if (scopes.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> scopesJson = new LinkedHashMap<>();
        scopes.forEach((name, grant) -> {
            Map<String, Object> scope = new LinkedHashMap<>();
            if (!grant.national().isEmpty()) {
                scope.put("national", List.copyOf(grant.national()));
            }
            if (!grant.constituencies().isEmpty()) {
                scope.put("constituencies", grant.constituencies().entrySet().stream()
                        .map(e -> Map.of("id", e.getKey(), "role", List.copyOf(e.getValue()))).toList());
            }
            scopesJson.put(name, scope);
        });
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("scopes", scopesJson);
        return context;
    }
}
