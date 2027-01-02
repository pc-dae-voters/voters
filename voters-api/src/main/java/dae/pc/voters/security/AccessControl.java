package dae.pc.voters.security;

import dae.pc.voters.entity.Role;
import dae.pc.voters.entity.Scope;
import dae.pc.voters.repository.ConstituencyRepository;
import dae.pc.voters.repository.RoleRepository;
import dae.pc.voters.repository.ScopeRepository;
import dae.pc.voters.service.BadRequestException;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Works out the records a user can perform an operation on, from their roles in each scope, see Grants, the roles
 * table, which says which operations each role allows, and the scopes table, which says which resources each scope
 * covers and the operations allowed on them. A user's access to a resource is the union of their access in every scope
 * that covers it. Citizens can also read their own and their children's records, see OWN_RESOURCES.
 * <p>
 * The roles, scopes and constituencies are cached for a minute, so changes to the tables take effect within a minute.
 */
@Component
public class AccessControl {

    /**
     * The resources whose own records a citizen can read: their citizen record, birth, marriages, voter registration
     * and its address, and their user.
     */
    public static final Set<String> OWN_RESOURCES = Set.of("citizens", "births", "marriages", "voters", "addresses", "users");

    /**
     * The chat service's resource, READ nationally in the chat scope lets a user use it, see canChat.
     */
    public static final String CHAT = "chat";

    private static final Duration CACHE_TTL = Duration.ofMinutes(1);

    private record Tables(List<Scope> scopes, Map<Integer, Role> roles, Set<Integer> constituencies, Instant loaded) {
    }

    private final ScopeRepository scopeRepository;
    private final RoleRepository roleRepository;
    private final ConstituencyRepository constituencyRepository;
    private volatile Tables tables;

    public AccessControl(ScopeRepository scopeRepository, RoleRepository roleRepository,
                         ConstituencyRepository constituencyRepository) {
        this.scopeRepository = scopeRepository;
        this.roleRepository = roleRepository;
        this.constituencyRepository = constituencyRepository;
    }

    /**
     * The signed in user, null if there isn't one.
     */
    public static VoterPrincipal currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof VoterPrincipal user ? user : null;
    }

    public static VoterPrincipal requireUser() {
        VoterPrincipal user = currentUser();
        if (user == null) {
            throw new AuthenticationCredentialsNotFoundException("Sign in to use the API");
        }
        return user;
    }

    private Tables tables() {
        Tables t = tables;
        if (t == null || t.loaded().plus(CACHE_TTL).isBefore(Instant.now())) {
            t = new Tables(scopeRepository.findAll(Sort.by("id")),
                    roleRepository.findAll().stream().collect(Collectors.toMap(Role::getId, r -> r)),
                    Set.copyOf(constituencyRepository.findAllIds()), Instant.now());
            tables = t;
        }
        return t;
    }

    public List<Scope> scopes() {
        return tables().scopes();
    }

    public Collection<Role> roles() {
        return tables().roles().values();
    }

    /**
     * A role's id, given its id or name, null if there is no such role.
     */
    public Integer roleId(Object idOrName) {
        Map<Integer, Role> roles = tables().roles();
        if (idOrName instanceof Number n) {
            return roles.containsKey(n.intValue()) ? n.intValue() : null;
        }
        String name = String.valueOf(idOrName).trim();
        return roles.values().stream().filter(r -> r.getName().equalsIgnoreCase(name)).map(Role::getId)
                .findFirst().orElse(null);
    }

    /**
     * Parses and checks a user's context, a BadRequestException if it's not valid.
     */
    public Grants parse(Map<String, Object> context) {
        Grants grants = Grants.parse(context, this::roleId);
        Map<String, Scope> scopes = scopes().stream().collect(Collectors.toMap(Scope::getName, s -> s));
        Set<Integer> constituencies = tables().constituencies();
        grants.scopes().forEach((name, grant) -> {
            Scope scope = scopes.get(name);
            if (scope == null) {
                throw new BadRequestException("Unknown scope " + name + ", the scopes are " + String.join(", ", scopes.keySet()));
            }
            if (!scope.isConstituencyScoped() && !grant.constituencies().isEmpty()) {
                throw new BadRequestException("The " + name + " scope only has national roles");
            }
            for (Integer id : grant.constituencies().keySet()) {
                if (!constituencies.contains(id)) {
                    throw new BadRequestException("Constituency " + id + " in the " + name + " scope does not exist");
                }
            }
        });
        return grants;
    }

    private boolean allows(Set<Integer> roleIds, Operation operation) {
        Map<Integer, Role> roles = tables().roles();
        String op = operation.name();
        return roleIds.stream().map(roles::get).filter(Objects::nonNull)
                .anyMatch(r -> Arrays.asList(r.getPermissions()).contains(op));
    }

    /**
     * Whether the user's own roles in the scope, in the constituency, or nationally if it's null, allow every
     * operation the roles allow, so they can grant them. A constituency's roles are the user's national roles unless
     * they have roles for that constituency.
     */
    public boolean holds(VoterPrincipal user, String scope, Integer constituency, Set<Integer> roleIds) {
        Grants.ScopeGrant grant = user.grants().scope(scope);
        Set<Integer> own = new HashSet<>(constituency == null ? grant.national()
                : grant.constituencies().getOrDefault(constituency, grant.national()));
        if (constituency == null || !grant.constituencies().containsKey(constituency)) {
            scopes().stream().filter(s -> s.getName().equals(scope) && s.getDefaultRoleId() != null)
                    .forEach(s -> own.add(s.getDefaultRoleId()));
        }
        return permissionsOf(own).containsAll(permissionsOf(roleIds));
    }

    private Set<String> permissionsOf(Set<Integer> roleIds) {
        Map<Integer, Role> roles = tables().roles();
        return roleIds.stream().map(roles::get).filter(Objects::nonNull)
                .flatMap(r -> Arrays.stream(r.getPermissions())).collect(Collectors.toSet());
    }

    public String roleName(Integer roleId) {
        Role role = tables().roles().get(roleId);
        return role != null ? role.getName() : String.valueOf(roleId);
    }

    /**
     * The user's access to a resource's records for the operation.
     */
    public Access access(VoterPrincipal user, String resource, Operation operation) {
        Access access = user.citizenId() != null && operation == Operation.READ && OWN_RESOURCES.contains(resource)
                ? Access.OWN : Access.NONE;
        for (Scope scope : scopes()) {
            List<String> operations = scope.getResources() != null ? scope.getResources().get(resource) : null;
            if (operations == null || !operations.contains(operation.name())) {
                continue;
            }
            Grants.ScopeGrant grant = user.grants().scope(scope.getName());
            Set<Integer> national = new HashSet<>(grant.national());
            if (scope.getDefaultRoleId() != null) {
                national.add(scope.getDefaultRoleId());
            }
            boolean nationally = allows(national, operation);
            if (!scope.isConstituencyScoped()) {
                access = nationally ? access.union(Access.ALL) : access;
                continue;
            }
            // A constituency's roles override the national roles for that constituency
            Set<Integer> listed = grant.constituencies().entrySet().stream()
                    .filter(e -> allows(e.getValue(), operation) != nationally)
                    .map(Map.Entry::getKey).collect(Collectors.toSet());
            access = access.union(nationally ? Access.allExcept(listed) : Access.only(listed));
        }
        return access;
    }

    /**
     * Whether the user may use the chat service, READ of the chat resource everywhere, which only the chat scope gives.
     */
    public boolean canChat(VoterPrincipal user) {
        return access(user, CHAT, Operation.READ).isAll();
    }

    /**
     * Matches the records the access allows.
     */
    public <E> Specification<E> restriction(VoterPrincipal user, Access access, ResourcePolicy<E> policy) {
        if (access.isAll()) {
            return (root, query, cb) -> cb.conjunction();
        }
        List<Specification<E>> any = new ArrayList<>();
        if (access.national()) {
            Set<Integer> included = new HashSet<>(tables().constituencies());
            included.removeAll(access.constituencies());
            any.add(policy.in(included));
            any.add(policy.unplaced());
        } else if (!access.constituencies().isEmpty()) {
            any.add(policy.in(access.constituencies()));
        }
        if (access.own() && !user.family().isEmpty()) {
            any.add(policy.own(user.family()));
        }
        return any.isEmpty() ? (root, query, cb) -> cb.disjunction() : Specification.anyOf(any);
    }

    /**
     * The operations the user can perform on each resource, on some of its records.
     */
    public Map<String, List<Operation>> permissions(VoterPrincipal user) {
        Set<String> resources = new TreeSet<>();
        scopes().forEach(scope -> resources.addAll(scope.getResources().keySet()));
        if (user.citizenId() != null) {
            resources.addAll(OWN_RESOURCES);
        }
        Map<String, List<Operation>> permissions = new LinkedHashMap<>();
        for (String resource : resources) {
            List<Operation> operations = Arrays.stream(Operation.values())
                    .filter(op -> !access(user, resource, op).isNone()).toList();
            if (!operations.isEmpty()) {
                permissions.put(resource, operations);
            }
        }
        return permissions;
    }
}
