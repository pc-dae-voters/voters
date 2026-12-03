package dae.pc.voters.security;

import java.util.Set;

/**
 * The signed in user, see TokenAuthenticationConverter.
 *
 * @param userId     the user's id
 * @param username   the user's username
 * @param citizenId  the user's citizen, null if they are not a citizen
 * @param family     the citizen and their children under 18, whose records the user can read, empty if they are not a
 *                   citizen
 * @param grants     the user's roles in each scope
 */
public record VoterPrincipal(Integer userId, String username, Integer citizenId, Set<Integer> family, Grants grants) {

    public VoterPrincipal {
        family = Set.copyOf(family);
    }
}
