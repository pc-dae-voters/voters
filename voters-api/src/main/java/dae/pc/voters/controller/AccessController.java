package dae.pc.voters.controller;

import dae.pc.voters.dto.RoleDto;
import dae.pc.voters.dto.ScopeDto;
import dae.pc.voters.entity.Role;
import dae.pc.voters.security.AccessControl;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The scopes and roles users' contexts refer to, see security.Grants, for any signed in user.
 */
@RestController
@RequestMapping("/api/access")
@CrossOrigin(origins = "*")
public class AccessController {

    private final AccessControl accessControl;

    public AccessController(AccessControl accessControl) {
        this.accessControl = accessControl;
    }

    @GetMapping("/scopes")
    public List<ScopeDto> scopes() {
        Map<Integer, String> roles = accessControl.roles().stream().collect(Collectors.toMap(Role::getId, Role::getName));
        return accessControl.scopes().stream()
                .map(s -> new ScopeDto(s.getName(), s.getDescription(), s.isConstituencyScoped(),
                        roles.get(s.getDefaultRoleId()), s.getResources()))
                .toList();
    }

    @GetMapping("/roles")
    public List<RoleDto> roles() {
        return accessControl.roles().stream()
                .sorted(Comparator.comparing(Role::getId))
                .map(r -> new RoleDto(r.getId(), r.getName(), r.getDescription(), Arrays.asList(r.getPermissions())))
                .toList();
    }
}
