package dae.pc.voters.dto;

import java.util.List;

/**
 * A role and the operations it allows, see db/roles.sql.
 */
public record RoleDto(
        Integer id,
        String name,
        String description,
        List<String> permissions
) {
}
