package dae.pc.voters.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Entity representing a user of the API, see db/users.sql. Citizens' usernames are their citizen id, administrators
 * may have no citizen. The context is the user's roles in each scope, see security.Grants.
 */
@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "username", nullable = false, unique = true, length = 64)
    private String username;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "citizen_id", unique = true)
    private Citizen citizen;

    // A bcrypt hash
    @Column(name = "password", nullable = false, length = 100)
    private String password;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "context", columnDefinition = "jsonb", nullable = false)
    private Map<String, Object> context = new HashMap<>();

    // Tokens with an older version are rejected
    @Column(name = "token_version", nullable = false)
    private int tokenVersion;

    @Column(name = "created", nullable = false, insertable = false, updatable = false)
    private Instant created;

    public User() {}

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }

    public Citizen getCitizen() { return citizen; }
    public void setCitizen(Citizen citizen) { this.citizen = citizen; }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }

    public Map<String, Object> getContext() { return context; }
    public void setContext(Map<String, Object> context) { this.context = context != null ? context : new HashMap<>(); }

    public int getTokenVersion() { return tokenVersion; }
    public void setTokenVersion(int tokenVersion) { this.tokenVersion = tokenVersion; }

    public Instant getCreated() { return created; }
}
