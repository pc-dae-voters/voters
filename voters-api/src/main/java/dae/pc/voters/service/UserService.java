package dae.pc.voters.service;

import dae.pc.voters.dto.UserDto;
import dae.pc.voters.entity.User;
import dae.pc.voters.repository.CitizenRepository;
import dae.pc.voters.repository.UserRepository;
import dae.pc.voters.security.Access;
import dae.pc.voters.security.AccessChecked;
import dae.pc.voters.security.AccessControl;
import dae.pc.voters.security.AdminBootstrap;
import dae.pc.voters.security.Grants;
import dae.pc.voters.security.Operation;
import dae.pc.voters.security.ResourcePolicy;
import dae.pc.voters.security.VoterPrincipal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Service for users. List filters: q, part of the username, name, words in the citizen's name, and citizenId. Giving a user roles needs the GRANT role in
 * the users scope, and taking them away the REVOKE role, nationally for national roles, or in the constituency for a
 * constituency's roles. Users can only grant roles they hold themselves, in that scope and constituency, or nationally.
 * setContext only changes a user's roles, so it needs GRANT or REVOKE, but not UPDATE.
 * <p>
 * Citizens' users are added and removed by UserSync, deleting a living adult citizen's user only lasts until the next
 * sync.
 */
@Service
public class UserService extends CrudService<User, UserDto, Integer> {

    private final CitizenRepository citizenRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccessControl accessControl;
    private final AdminBootstrap adminBootstrap;

    @Autowired
    public UserService(UserRepository repository, CitizenRepository citizenRepository, PasswordEncoder passwordEncoder,
                       AccessControl accessControl, AdminBootstrap adminBootstrap) {
        super(repository, "User", "users");
        this.citizenRepository = citizenRepository;
        this.passwordEncoder = passwordEncoder;
        this.accessControl = accessControl;
        this.adminBootstrap = adminBootstrap;
    }

    @Override
    protected UserDto toDto(User u) {
        var citizen = u.getCitizen();
        return new UserDto(u.getId(), u.getUsername(), citizen != null ? citizen.getId() : null, Names.of(citizen),
                u.getContext(), null);
    }

    @Override
    protected User newEntity() {
        return new User();
    }

    @Override
    protected void apply(UserDto dto, User u) {
        var citizen = reference(citizenRepository, dto.citizenId(), "Citizen");
        String username = dto.username() != null && !dto.username().isBlank() ? dto.username().trim()
                : citizen != null ? String.valueOf(citizen.getId()) : null;
        if (username == null) {
            throw new BadRequestException("username is required for a user who is not a citizen");
        }
        if (!username.equals(u.getUsername()) && ((UserRepository) repository).findByUsername(username).isPresent()) {
            throw new BadRequestException("There is already a user called " + username);
        }
        if (citizen != null && ((UserRepository) repository).findByCitizenId(citizen.getId())
                .filter(other -> !other.getId().equals(u.getId())).isPresent()) {
            throw new BadRequestException("Citizen " + citizen.getId() + " already has a user");
        }
        if (dto.password() != null && !dto.password().isBlank()) {
            if (adminBootstrap.isPasswordManaged(u)) {
                throw new BadRequestException("This user's password is set by VOTERS_ADMIN_PASSWORD, change it there");
            }
            u.setPassword(passwordEncoder.encode(dto.password()));
        } else if (u.getPassword() == null) {
            throw new BadRequestException("password is required for a new user");
        }
        Map<String, Object> context = dto.context() != null ? dto.context() : new HashMap<>();
        checkGrants(accessControl.parse(u.getContext()), accessControl.parse(context));
        u.setUsername(username);
        u.setCitizen(citizen);
        u.setContext(context);
    }

    /**
     * Replaces the user's roles, see security.Grants.
     */
    @AccessChecked(operation = Operation.READ)
    public UserDto setContext(Integer id, Map<String, Object> context) {
        User user = find(id);
        Map<String, Object> newContext = context != null ? context : new HashMap<>();
        checkGrants(accessControl.parse(user.getContext()), accessControl.parse(newContext));
        user.setContext(newContext);
        return toDto(repository.saveAndFlush(user));
    }

    /**
     * Checks the signed in user can give the roles that are added, which they must hold themselves, and take away the
     * ones that are removed.
     */
    private void checkGrants(Grants before, Grants after) {
        VoterPrincipal user = AccessControl.requireUser();
        Access grant = accessControl.access(user, getResource(), Operation.GRANT);
        Access revoke = accessControl.access(user, getResource(), Operation.REVOKE);
        Set<String> scopes = new HashSet<>(before.scopes().keySet());
        scopes.addAll(after.scopes().keySet());
        for (String scope : scopes) {
            Grants.ScopeGrant was = before.scope(scope);
            Grants.ScopeGrant now = after.scope(scope);
            check(user, grant, revoke, scope, null, was.national(), now.national());
            Set<Integer> constituencies = new HashSet<>(was.constituencies().keySet());
            constituencies.addAll(now.constituencies().keySet());
            for (Integer constituency : constituencies) {
                check(user, grant, revoke, scope, constituency, was.constituencies().getOrDefault(constituency, Set.of()),
                        now.constituencies().getOrDefault(constituency, Set.of()));
            }
        }
    }

    private void check(VoterPrincipal user, Access grant, Access revoke, String scope, Integer constituency,
                       Set<Integer> was, Set<Integer> now) {
        String where = constituency == null ? "nationally" : "in constituency " + constituency;
        Set<Integer> added = new HashSet<>(now);
        added.removeAll(was);
        if (!added.isEmpty() && !allows(grant, constituency)) {
            throw new AccessDeniedException("You can't grant roles in the " + scope + " scope " + where);
        }
        for (Integer role : added) {
            if (!accessControl.holds(user, scope, constituency, Set.of(role))) {
                throw new AccessDeniedException("You can't grant " + accessControl.roleName(role) + " in the " + scope
                        + " scope " + where + ", you don't have it yourself");
            }
        }
        if (!now.containsAll(was) && !allows(revoke, constituency)) {
            throw new AccessDeniedException("You can't revoke roles in the " + scope + " scope " + where);
        }
    }

    /**
     * National roles need national access, a constituency's roles access in the constituency.
     */
    private static boolean allows(Access access, Integer constituency) {
        return constituency == null ? access.national() : access.allows(constituency);
    }

    @Override
    protected Specification<User> filter(Filters<User> filters) {
        return filters
                .add(filters.get("q"), q -> (root, query, cb) -> Filters.contains(cb, root.get("username"), q))
                .add(filters.get("name"), n -> Names.matching(n, root -> root.join("citizen")))
                .equal(filters.getInt("citizenId"), root -> root.get("citizen").get("id"))
                .build();
    }

    /**
     * A user is in their citizen's domicile's constituencies, users who aren't citizens are in none, and is their
     * citizen's own record.
     */
    @Override
    public ResourcePolicy<User> accessPolicy() {
        return new ResourcePolicy<>() {
            @Override
            public Specification<User> in(Set<Integer> constituencies) {
                return (root, query, cb) -> Domicile.citizenIn(root.get("citizen").get("id"), constituencies, query, cb);
            }

            @Override
            public Specification<User> own(Set<Integer> citizenIds) {
                return (root, query, cb) -> root.get("citizen").get("id").in(citizenIds);
            }
        };
    }
}
