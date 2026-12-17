package dae.pc.voters.service;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.dto.BallotDto;
import dae.pc.voters.dto.CandidateDto;
import dae.pc.voters.metrics.VotersMetrics;
import dae.pc.voters.metrics.VotersMetrics.VoteRefused;
import dae.pc.voters.security.VoterPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

/**
 * The secret ballot, see docs/spec/elections.md section 7.3. A vote records that the voter has voted, a ballot paper,
 * and their choice, a vote, separately, so the choice can't be traced back to them. Both are written in one transaction
 * holding a share lock on the election row, so the election manager's close, which takes it FOR UPDATE, waits for
 * ballots being cast and none are cast after it.
 */
@Service
public class BallotService {

    private final JdbcTemplate jdbc;
    private final ElectionData electionData;
    private final SimClock clock;
    private final VotersMetrics metrics;

    public BallotService(JdbcTemplate jdbc, ElectionData electionData, SimClock clock, VotersMetrics metrics) {
        this.jdbc = jdbc;
        this.metrics = metrics;
        this.electionData = electionData;
        this.clock = clock;
    }

    /**
     * The user's ballot in the open, or next scheduled, contest in the constituency they're registered in.
     */
    @Transactional(readOnly = true)
    public BallotDto ballot(VoterPrincipal user) {
        Integer citizenId = requireCitizen(user);
        List<Map<String, Object>> contests = jdbc.queryForList("""
                SELECT ct.id, v.id AS voter_id FROM voters v
                JOIN address_constituencies ac ON ac.address_id = v.address_id
                JOIN contests ct ON ct.constituency_id = ac.constituency_id
                JOIN elections e ON e.id = ct.election_id AND e.status IN ('SCHEDULED', 'OPEN')
                WHERE v.citizen_id = ?
                ORDER BY e.status = 'OPEN' DESC, e.election_date LIMIT 1
                """, citizenId);
        if (contests.isEmpty()) {
            throw new NotFoundException("There's no election in your constituency");
        }
        int contestId = ((Number) contests.get(0).get("id")).intValue();
        long voterId = ((Number) contests.get(0).get("voter_id")).longValue();
        return toDto(contestId, voterId);
    }

    private BallotDto toDto(int contestId, long voterId) {
        Map<String, Object> c = jdbc.queryForMap("""
                SELECT e.id AS election_id, e.name, e.election_date, e.polls_open, e.polls_close, e.status,
                       ct.constituency_id, k.name AS constituency,
                       EXISTS (SELECT 1 FROM ballot_papers b WHERE b.contest_id = ct.id AND b.voter_id = ?) AS voted
                FROM contests ct JOIN elections e ON e.id = ct.election_id
                JOIN constituencies k ON k.id = ct.constituency_id WHERE ct.id = ?
                """, voterId, contestId);
        LocalDate date = ((Date) c.get("election_date")).toLocalDate();
        LocalTime open = ((java.sql.Time) c.get("polls_open")).toLocalTime();
        LocalTime close = ((java.sql.Time) c.get("polls_close")).toLocalTime();
        List<CandidateDto> candidates = electionData.result(contestId).candidates();
        return new BallotDto(contestId, ((Number) c.get("election_id")).intValue(), (String) c.get("name"), date,
                open, close, ((Number) c.get("constituency_id")).intValue(), (String) c.get("constituency"),
                "OPEN".equals(c.get("status")) && pollsOpen(date, open, close), (Boolean) c.get("voted"), candidates);
    }

    private boolean pollsOpen(LocalDate date, LocalTime open, LocalTime close) {
        LocalDateTime now = clock.now();
        return now.toLocalDate().equals(date) && !now.toLocalTime().isBefore(open) && now.toLocalTime().isBefore(close);
    }

    /**
     * Casts the user's vote, the contest's INVALID candidate spoils the ballot.
     *
     * @throws AccessDeniedException if the user can't vote in the contest
     * @throws ConflictException     if they've voted already or the polls aren't open
     */
    @Transactional
    public BallotDto vote(VoterPrincipal user, int contestId, int candidateId) {
        Integer citizenId = requireCitizen(user);
        List<Map<String, Object>> elections = jdbc.queryForList("""
                SELECT e.id, e.status, e.election_date, e.polls_open, e.polls_close, ct.constituency_id
                FROM contests ct JOIN elections e ON e.id = ct.election_id WHERE ct.id = ?
                FOR SHARE OF e
                """, contestId);
        if (elections.isEmpty()) {
            throw new NotFoundException("Contest", contestId);
        }
        Map<String, Object> e = elections.get(0);
        LocalDate date = ((Date) e.get("election_date")).toLocalDate();
        if (!"OPEN".equals(e.get("status")) || !pollsOpen(date, ((java.sql.Time) e.get("polls_open")).toLocalTime(),
                ((java.sql.Time) e.get("polls_close")).toLocalTime())) {
            metrics.voteRefused(VoteRefused.POLLS_CLOSED);
            throw new ConflictException("The polls aren't open, they're open from " + e.get("polls_open") + " to "
                    + e.get("polls_close") + " on " + date);
        }
        Integer inContest = jdbc.queryForObject("SELECT count(*) FROM candidates WHERE id = ? AND contest_id = ?",
                Integer.class, candidateId, contestId);
        if (inContest == null || inContest == 0) {
            metrics.voteRefused(VoteRefused.NOT_A_CANDIDATE);
            throw new BadRequestException("Candidate " + candidateId + " isn't standing in contest " + contestId);
        }
        Long voterId = electionData.electorIn(citizenId, ((Number) e.get("constituency_id")).intValue(), date);
        if (voterId == null) {
            metrics.voteRefused(VoteRefused.NOT_ELIGIBLE);
            throw new AccessDeniedException("You can't vote in this contest, you must be a British or naturalised "
                    + "citizen, at least 18 and registered at an address in the constituency");
        }
        int inserted = jdbc.update("INSERT INTO ballot_papers (contest_id, voter_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                contestId, voterId);
        if (inserted == 0) {
            metrics.voteRefused(VoteRefused.ALREADY_VOTED);
            throw new ConflictException("You've already voted in this contest");
        }
        jdbc.update("INSERT INTO votes (contest_id, candidate_id) VALUES (?, ?)", contestId, candidateId);
        metrics.voteCast();
        return toDto(contestId, voterId);
    }

    private static Integer requireCitizen(VoterPrincipal user) {
        if (user.citizenId() == null) {
            throw new NotFoundException("Only citizens have a ballot, your user isn't a citizen's");
        }
        return user.citizenId();
    }
}
