package dae.pc.voters.dto;

import java.util.List;
import java.util.Map;

/**
 * A scope, the resources it covers and the operations a role in it can perform on each, see db/scopes.sql.
 */
public record ScopeDto(
        String name,
        String description,
        boolean constituencyScoped,
        String defaultRole,
        Map<String, List<String>> resources
) {
}
