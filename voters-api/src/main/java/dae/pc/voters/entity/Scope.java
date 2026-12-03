package dae.pc.voters.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.List;
import java.util.Map;

/**
 * Entity representing a scope, or group, users can be given roles in, see db/scopes.sql. The resources are the API's
 * resources the scope covers, with the operations a role in the scope can perform on each.
 */
@Entity
@Table(name = "scopes")
public class Scope {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "name", nullable = false, unique = true, length = 50)
    private String name;

    @Column(name = "description")
    private String description;

    // Otherwise roles can only be given nationally
    @Column(name = "constituency_scoped", nullable = false)
    private boolean constituencyScoped;

    // The national role every signed in user has in the scope, if any
    @Column(name = "default_role_id")
    private Integer defaultRoleId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "resources", columnDefinition = "jsonb", nullable = false)
    private Map<String, List<String>> resources;

    public Scope() {}

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public boolean isConstituencyScoped() { return constituencyScoped; }
    public void setConstituencyScoped(boolean constituencyScoped) { this.constituencyScoped = constituencyScoped; }

    public Integer getDefaultRoleId() { return defaultRoleId; }
    public void setDefaultRoleId(Integer defaultRoleId) { this.defaultRoleId = defaultRoleId; }

    public Map<String, List<String>> getResources() { return resources; }
    public void setResources(Map<String, List<String>> resources) { this.resources = resources; }
}
