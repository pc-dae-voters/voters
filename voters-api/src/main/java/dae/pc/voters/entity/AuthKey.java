package dae.pc.voters.entity;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * Entity representing a key the API signs its tokens with, see db/auth-keys.sql.
 */
@Entity
@Table(name = "auth_keys")
public class AuthKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "secret", nullable = false)
    private byte[] secret;

    @Column(name = "created", nullable = false, insertable = false, updatable = false)
    private Instant created;

    public AuthKey() {}

    public Integer getId() { return id; }

    public byte[] getSecret() { return secret; }
    public void setSecret(byte[] secret) { this.secret = secret; }

    public Instant getCreated() { return created; }
}
