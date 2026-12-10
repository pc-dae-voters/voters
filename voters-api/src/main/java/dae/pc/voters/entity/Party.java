package dae.pc.voters.entity;

import jakarta.persistence.*;

/**
 * A political party, see db/parties.sql. Parties that abstain don't take their seats, e.g. Sinn Féin.
 */
@Entity
@Table(name = "parties")
public class Party {

    @Id
    @Column(name = "code", length = 10)
    private String code;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "colour", nullable = false, length = 7)
    private String colour;

    @Column(name = "abstains", nullable = false)
    private Boolean abstains;

    public Party() {}

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getColour() { return colour; }
    public void setColour(String colour) { this.colour = colour; }

    public Boolean getAbstains() { return abstains; }
    public void setAbstains(Boolean abstains) { this.abstains = abstains; }
}
