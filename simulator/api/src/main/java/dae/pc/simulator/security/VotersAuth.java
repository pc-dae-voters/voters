package dae.pc.simulator.security;

import java.util.Optional;

/**
 * Finds the user a bearer token belongs to.
 */
public interface VotersAuth {

    /** The token's user, empty if the token isn't valid. */
    Optional<VotersUser> user(String token);
}
