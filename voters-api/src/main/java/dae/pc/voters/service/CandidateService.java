package dae.pc.voters.service;

import dae.pc.voters.dto.CandidateDto;
import dae.pc.voters.entity.Candidate;
import dae.pc.voters.entity.Contest;
import dae.pc.voters.repository.CandidateRepository;
import dae.pc.voters.repository.CitizenRepository;
import dae.pc.voters.repository.ContestRepository;
import dae.pc.voters.repository.PartyRepository;
import dae.pc.voters.security.ResourcePolicy;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Service for candidates. Candidates can be nominated, changed and withdrawn while their election is SCHEDULED, by
 * national elections admins or the contest's constituency's. A candidate must be eligible to vote on polling day (D4)
 * and can only stand in one contest in an election, a party can only have one candidate in a contest, apart from
 * independents, IND. Each contest's INVALID candidate is created with it.
 * <p>
 * List filters: contestId, electionId, constituencyId, citizenId and partyCode.
 */
@Service
public class CandidateService extends CrudService<Candidate, CandidateDto, Integer> {

    private final ContestRepository contestRepository;
    private final PartyRepository partyRepository;
    private final CitizenRepository citizenRepository;
    private final ElectionData electionData;
    private final JdbcTemplate jdbc;

    public CandidateService(CandidateRepository repository, ContestRepository contestRepository,
                            PartyRepository partyRepository, CitizenRepository citizenRepository,
                            ElectionData electionData, JdbcTemplate jdbc) {
        super(repository, "Candidate", "candidates");
        this.contestRepository = contestRepository;
        this.partyRepository = partyRepository;
        this.citizenRepository = citizenRepository;
        this.electionData = electionData;
        this.jdbc = jdbc;
    }

    @Override
    protected CandidateDto toDto(Candidate c) {
        return electionData.result(c.getContest().getId()).candidates().stream()
                .filter(d -> d.id().equals(c.getId())).findFirst()
                .orElseThrow(() -> new NotFoundException("Candidate", c.getId()));
    }

    @Override
    protected Candidate newEntity() {
        Candidate c = new Candidate();
        c.setNominatedBy("admin");
        return c;
    }

    @Override
    protected void apply(CandidateDto dto, Candidate c) {
        Contest contest = reference(contestRepository, dto.contestId(), "Contest");
        if (c.getId() != null) {
            if (!c.getContest().getId().equals(contest.getId())) {
                throw new BadRequestException("A candidate can't move to another contest, withdraw them and nominate them there");
            }
            if ("INVALID".equals(c.getParty().getCode())) {
                throw new BadRequestException("The INVALID candidate, for spoilt ballots, can't be changed");
            }
        }
        requireScheduled(contest);
        String partyCode = dto.partyCode().trim().toUpperCase();
        if (partyCode.equals("INVALID")) {
            throw new BadRequestException("Each contest has its INVALID candidate, for spoilt ballots, already");
        }
        if (dto.citizenId() == null) {
            throw new BadRequestException("A candidate needs their citizenId");
        }
        var citizen = reference(citizenRepository, dto.citizenId(), "Citizen");
        var election = contest.getElection();
        if (!electionData.eligible(citizen.getId(), election.getElectionDate())) {
            throw new BadRequestException("Citizen " + citizen.getId() + " can't stand, a candidate must be a British or "
                    + "naturalised citizen, alive and at least 18 on " + election.getElectionDate());
        }
        Integer elsewhere = jdbc.queryForObject("""
                SELECT count(*) FROM candidates c JOIN contests ct ON ct.id = c.contest_id
                WHERE c.citizen_id = ? AND ct.election_id = ? AND c.id <> COALESCE(?, -1)
                """, Integer.class, citizen.getId(), election.getId(), c.getId());
        if (elsewhere != null && elsewhere > 0) {
            throw new ConflictException("Citizen " + citizen.getId() + " is already standing in " + election.getName());
        }
        if (!partyCode.equals("IND")) {
            Integer standing = jdbc.queryForObject(
                    "SELECT count(*) FROM candidates WHERE contest_id = ? AND party_code = ? AND id <> COALESCE(?, -1)",
                    Integer.class, contest.getId(), partyCode, c.getId());
            if (standing != null && standing > 0) {
                throw new ConflictException(partyCode + " already has a candidate in this contest");
            }
        }
        c.setContest(contest);
        c.setParty(reference(partyRepository, partyCode, "Party"));
        c.setCitizen(citizen);
    }

    @Override
    public void delete(Integer id) {
        Candidate c = find(id);
        if ("INVALID".equals(c.getParty().getCode())) {
            throw new BadRequestException("The INVALID candidate, for spoilt ballots, can't be withdrawn");
        }
        requireScheduled(c.getContest());
        super.delete(id);
    }

    private static void requireScheduled(Contest contest) {
        var election = contest.getElection();
        if (!"SCHEDULED".equals(election.getStatus())) {
            throw new ConflictException(election.getName() + " is " + election.getStatus()
                    + ", candidates can only be changed while it's SCHEDULED");
        }
    }

    @Override
    protected Specification<Candidate> filter(Filters<Candidate> filters) {
        return filters
                .equal(filters.getInt("contestId"), root -> root.get("contest").get("id"))
                .equal(filters.getInt("electionId"), root -> root.get("contest").get("election").get("id"))
                .equal(filters.getInt("constituencyId"), root -> root.get("contest").get("constituency").get("id"))
                .equal(filters.getInt("citizenId"), root -> root.get("citizen").get("id"))
                .add(filters.get("partyCode"), p -> (root, query, cb) -> cb.equal(root.get("party").get("code"), p.toUpperCase()))
                .build();
    }

    @Override
    protected Sort defaultSort() {
        return Sort.by(Sort.Direction.DESC, "contest.election.electionDate").and(Sort.by("contest.id", "id"));
    }

    /** A candidate is in their contest's constituency. */
    @Override
    public ResourcePolicy<Candidate> accessPolicy() {
        return ContestService.inConstituency(root -> root.get("contest").get("constituency").get("id"));
    }
}
