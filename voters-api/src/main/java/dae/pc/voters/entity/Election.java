package dae.pc.voters.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.Formula;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * A general election or a by-election, see db/elections.sql. Its status is changed by the election manager.
 */
@Entity
@Table(name = "elections")
public class Election {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "election_date", nullable = false)
    private LocalDate electionDate;

    @Column(name = "type", nullable = false, length = 12)
    private String type;

    @Column(name = "status", nullable = false, length = 10)
    private String status;

    @Column(name = "polls_open", nullable = false)
    private LocalTime pollsOpen;

    @Column(name = "polls_close", nullable = false)
    private LocalTime pollsClose;

    @Column(name = "opened_at")
    private LocalDateTime openedAt;

    @Column(name = "closed_at")
    private LocalDateTime closedAt;

    @Column(name = "declared_at")
    private LocalDateTime declaredAt;

    @Column(name = "created_by", nullable = false, length = 20)
    private String createdBy;

    @Column(name = "created", insertable = false, updatable = false)
    private LocalDateTime created;

    // Read-only, a by-election's constituency name, so lists can be sorted by it. Null for a general election
    @Formula("(SELECT min(c.name) FROM contests ct JOIN constituencies c ON c.id = ct.constituency_id"
            + " WHERE ct.election_id = id AND type = 'BY_ELECTION')")
    private String constituencyName;

    public Election() {}

    public String getConstituencyName() { return constituencyName; }

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public LocalDate getElectionDate() { return electionDate; }
    public void setElectionDate(LocalDate electionDate) { this.electionDate = electionDate; }

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public LocalTime getPollsOpen() { return pollsOpen; }
    public void setPollsOpen(LocalTime pollsOpen) { this.pollsOpen = pollsOpen; }

    public LocalTime getPollsClose() { return pollsClose; }
    public void setPollsClose(LocalTime pollsClose) { this.pollsClose = pollsClose; }

    public LocalDateTime getOpenedAt() { return openedAt; }
    public void setOpenedAt(LocalDateTime openedAt) { this.openedAt = openedAt; }

    public LocalDateTime getClosedAt() { return closedAt; }
    public void setClosedAt(LocalDateTime closedAt) { this.closedAt = closedAt; }

    public LocalDateTime getDeclaredAt() { return declaredAt; }
    public void setDeclaredAt(LocalDateTime declaredAt) { this.declaredAt = declaredAt; }

    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }

    public String getConstituencyName() { return constituencyName; }

    public LocalDateTime getCreated() { return created; }
    public void setCreated(LocalDateTime created) { this.created = created; }
}
