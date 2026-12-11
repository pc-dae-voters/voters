package dae.pc.voters.entity;

import jakarta.persistence.*;
import java.time.LocalDate;

/**
 * A seat left vacant by its member's death or resignation, see db/vacancies.sql.
 */
@Entity
@Table(name = "vacancies")
public class Vacancy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "constituency_id", nullable = false)
    private Constituency constituency;

    @Column(name = "member_citizen_id")
    private Integer memberCitizenId;

    @Column(name = "party_code")
    private String partyCode;

    @Column(name = "contest_id")
    private Integer contestId;

    @Column(name = "vacated_on", nullable = false)
    private LocalDate vacatedOn;

    @Column(name = "reason", nullable = false, length = 12)
    private String reason;

    @Column(name = "by_election_id")
    private Integer byElectionId;

    @Column(name = "filled_on")
    private LocalDate filledOn;

    public Vacancy() {}

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public Constituency getConstituency() { return constituency; }
    public void setConstituency(Constituency constituency) { this.constituency = constituency; }

    public Integer getMemberCitizenId() { return memberCitizenId; }
    public void setMemberCitizenId(Integer memberCitizenId) { this.memberCitizenId = memberCitizenId; }

    public String getPartyCode() { return partyCode; }
    public void setPartyCode(String partyCode) { this.partyCode = partyCode; }

    public Integer getContestId() { return contestId; }
    public void setContestId(Integer contestId) { this.contestId = contestId; }

    public LocalDate getVacatedOn() { return vacatedOn; }
    public void setVacatedOn(LocalDate vacatedOn) { this.vacatedOn = vacatedOn; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public Integer getByElectionId() { return byElectionId; }
    public void setByElectionId(Integer byElectionId) { this.byElectionId = byElectionId; }

    public LocalDate getFilledOn() { return filledOn; }
    public void setFilledOn(LocalDate filledOn) { this.filledOn = filledOn; }
}
