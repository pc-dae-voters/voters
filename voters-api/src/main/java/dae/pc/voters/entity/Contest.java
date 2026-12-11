package dae.pc.voters.entity;

import jakarta.persistence.*;

/**
 * An election in one constituency, see db/contests.sql.
 */
@Entity
@Table(name = "contests")
public class Contest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "election_id", nullable = false)
    private Election election;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "constituency_id", nullable = false)
    private Constituency constituency;

    @Column(name = "electorate")
    private Integer electorate;

    @Column(name = "winner_candidate_id")
    private Integer winnerCandidateId;

    public Contest() {}

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public Election getElection() { return election; }
    public void setElection(Election election) { this.election = election; }

    public Constituency getConstituency() { return constituency; }
    public void setConstituency(Constituency constituency) { this.constituency = constituency; }

    public Integer getElectorate() { return electorate; }
    public void setElectorate(Integer electorate) { this.electorate = electorate; }

    public Integer getWinnerCandidateId() { return winnerCandidateId; }
    public void setWinnerCandidateId(Integer winnerCandidateId) { this.winnerCandidateId = winnerCandidateId; }
}
