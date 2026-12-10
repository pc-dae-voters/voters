package dae.pc.simulator.security;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The signed in user, from voters-api's /api/auth/me: permissions are the operations the user can perform on each
 * resource, e.g. {"simulator": ["READ", "UPDATE"]}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record VotersUser(Integer id, String username, String name, Integer citizenId, Map<String, List<String>> permissions) {

    /** Whether the user can perform the operation on the simulator. */
    public boolean can(String operation) {
        return permissions != null && permissions.getOrDefault("simulator", List.of()).contains(operation);
    }
}
