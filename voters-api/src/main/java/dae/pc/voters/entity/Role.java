package dae.pc.voters.entity;

import jakarta.persistence.*;

/**
 * Entity representing a role a user can hold in a scope, see db/roles.sql. The permissions are operation names, see
 * security.Operation.
 */
@Entity
@Table(name = "roles")
public class Role {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "name", nullable = false, unique = true, length = 20)
    private String name;

    @Column(name = "permissions", nullable = false, columnDefinition = "text[]")
    private String[] permissions;

    @Column(name = "description")
    private String description;

    public Role() {}

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String[] getPermissions() { return permissions; }
    public void setPermissions(String[] permissions) { this.permissions = permissions; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
}
