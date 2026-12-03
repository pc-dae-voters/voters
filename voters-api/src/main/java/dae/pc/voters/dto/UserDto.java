package dae.pc.voters.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Size;

import java.util.Map;

/**
 * A user. The username defaults to the citizen's id, citizenName is read-only. The context is the user's roles in each
 * scope, see security.Grants, changing it needs the GRANT or REVOKE role in the users scope. The password is
 * write-only, it's required to create a user and kept if it's not given on update.
 */
public record UserDto(
        Integer id,
        @Size(max = 64) String username,
        Integer citizenId,
        String citizenName,
        Map<String, Object> context,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @Size(min = 8, max = 72) String password
) {
}
