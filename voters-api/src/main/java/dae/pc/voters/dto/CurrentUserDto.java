package dae.pc.voters.dto;

import dae.pc.voters.security.Operation;

import java.util.List;
import java.util.Map;

/**
 * The signed in user. permissions are the operations they can perform on each resource, on some of its records, which
 * the web UI uses to show what they can do.
 */
public record CurrentUserDto(
        Integer id,
        String username,
        Integer citizenId,
        String name,
        Map<String, Object> context,
        Map<String, List<Operation>> permissions
) {
}
