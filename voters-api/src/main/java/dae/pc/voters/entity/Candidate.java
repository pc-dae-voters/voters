package dae.pc.voters.entity;

import jakarta.persistence.*;

/**
 * A candidate in a contest, see db/candidates.sql. Each contest has an INVALID candidate, with no citizen, for spoilt ballots.
 */
@Entity
@Table(name = "candidates")
public class Candidate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "contest_id", nullable = false)
    private Contest contest;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "party_code", nullable = false)
    private Party party;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "citizen_id")
    private Citizen citizen;

    @Column(name = "votes")
    private Integer votes;

    @Column(name = "nominated_by", nullable = false, length = 20)
    private String nominatedBy;

    public Candidate() {}

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public Contest getContest() { return contest; }
    public void setContest(Contest contest) { this.contest = contest; }

    public Party getParty() { return party; }
    public void setParty(Party party) { this.party = party; }

    public Citizen getCitizen() { return citizen; }
    public void setCitizen(Citizen citizen) { this.citizen = citizen; }

    public Integer getVotes() { return votes; }
    public void setVotes(Integer votes) { this.votes = votes; }

    public String getNominatedBy() { return nominatedBy; }
    public void setNominatedBy(String nominatedBy) { this.nominatedBy = nominatedBy; }
}
