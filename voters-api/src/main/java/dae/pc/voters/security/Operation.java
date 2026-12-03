package dae.pc.voters.security;


/**
 * The operations a role can allow, see db/roles.sql. GRANT and REVOKE only apply to users, they allow giving users
 * roles and taking them away.
 */
public enum Operation {
    READ, CREATE, UPDATE, DELETE, GRANT, REVOKE
}
