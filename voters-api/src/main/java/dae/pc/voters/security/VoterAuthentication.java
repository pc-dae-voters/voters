package dae.pc.voters.security;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;

/**
 * A request's authentication, from its bearer token.
 */
public class VoterAuthentication extends AbstractAuthenticationToken {

    private final VoterPrincipal principal;
    private final Jwt token;

    public VoterAuthentication(VoterPrincipal principal, Jwt token) {
        super(List.of());
        this.principal = principal;
        this.token = token;
        setAuthenticated(true);
    }

    @Override
    public VoterPrincipal getPrincipal() {
        return principal;
    }

    @Override
    public Jwt getCredentials() {
        return token;
    }

    @Override
    public String getName() {
        return principal.username();
    }
}
