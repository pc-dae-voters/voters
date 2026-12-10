package dae.pc.voters.service;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.dto.CandidateDto;
import dae.pc.voters.dto.MemberDto;
import dae.pc.voters.dto.SeatVacancyDto;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The members of parliament and vacant seats on a date, from db/extras.sql's members_on and the vacancies table.
 * Today's are cached for a few seconds, as every page of constituencies shows them.
 */
@Component
public class ElectionData {

    private static final Duration CACHE_TTL = Duration.ofSeconds(5);

    static final String MEMBERS_SQL = """
            SELECT m.constituency_id, k.name AS constituency, m.citizen_id, v.id AS voter_id,
                   TRIM(COALESCE(fn.name, '') || ' ' || COALESCE(sn.name, '')) AS name,
                   m.party_code, p.name AS party_name, p.colour, m.contest_id, m.election_id, m.election_date,
                   e.type = 'BY_ELECTION' AS by_election
            FROM members_on(?) m
            JOIN constituencies k ON k.id = m.constituency_id
            JOIN elections e ON e.id = m.election_id
            JOIN parties p ON p.code = m.party_code
            LEFT JOIN citizen c ON c.id = m.citizen_id
            LEFT JOIN first_names fn ON fn.id = c.first_name_id
            LEFT JOIN surnames sn ON sn.id = c.surname_id
            LEFT JOIN voters v ON v.citizen_id = m.citizen_id
            ORDER BY k.name
            """;

    static final String VACANCIES_SQL = """
            SELECT v.constituency_id, k.name AS constituency, v.party_code, v.vacated_on, v.reason, v.by_election_id,
                   e.election_date AS by_election_date
            FROM vacancies v
            JOIN constituencies k ON k.id = v.constituency_id
            LEFT JOIN elections e ON e.id = v.by_election_id
            WHERE v.vacated_on <= ? AND (v.filled_on IS NULL OR v.filled_on > ?)
            ORDER BY k.name
            """;

    private record Seats(LocalDate date, Map<Integer, MemberDto> members, Map<Integer, SeatVacancyDto> vacancies,
                         Instant loaded) {
    }

    private final JdbcTemplate jdbc;
    private final SimClock clock;
    private volatile Seats today;

    public ElectionData(JdbcTemplate jdbc, SimClock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public List<MemberDto> members(LocalDate date) {
        return jdbc.query(MEMBERS_SQL, ElectionData::member, Date.valueOf(date));
    }

    public List<SeatVacancyDto> vacancies(LocalDate date) {
        return jdbc.query(VACANCIES_SQL, ElectionData::vacancy, Date.valueOf(date), Date.valueOf(date));
    }

    private Seats seatsToday() {
        LocalDate date = clock.today();
        Seats s = today;
        if (s == null || !s.date().equals(date) || s.loaded().plus(CACHE_TTL).isBefore(Instant.now())) {
            s = new Seats(date, byConstituency(members(date), MemberDto::constituencyId),
                    byConstituency(vacancies(date), SeatVacancyDto::constituencyId), Instant.now());
            today = s;
        }
        return s;
    }

    /** Forgets today's members, after a change to them, e.g. a by-election is called. */
    public void changed() {
        today = null;
    }

    public MemberDto memberToday(Integer constituencyId) {
        return seatsToday().members().get(constituencyId);
    }

    public SeatVacancyDto vacancyToday(Integer constituencyId) {
        return seatsToday().vacancies().get(constituencyId);
    }

    /** The constituencies whose sitting member is in the party. */
    public Set<Integer> heldBy(String partyCode) {
        return seatsToday().members().values().stream().filter(m -> m.partyCode().equalsIgnoreCase(partyCode))
                .map(MemberDto::constituencyId).collect(Collectors.toSet());
    }

    public Set<Integer> vacantSeats() {
        return seatsToday().vacancies().keySet();
    }

    static final String CANDIDATES_SQL = """
            SELECT c.id, c.contest_id, ct.election_id, e.name AS election, e.status, ct.constituency_id,
                   k.name AS constituency, c.party_code, p.name AS party_name, p.colour, c.citizen_id, v.id AS voter_id,
                   TRIM(COALESCE(fn.name, '') || ' ' || COALESCE(sn.name, '')) AS name, c.votes, c.nominated_by,
                   ct.winner_candidate_id
            FROM candidates c
            JOIN contests ct ON ct.id = c.contest_id
            JOIN elections e ON e.id = ct.election_id
            JOIN constituencies k ON k.id = ct.constituency_id
            JOIN parties p ON p.code = c.party_code
            LEFT JOIN citizen z ON z.id = c.citizen_id
            LEFT JOIN first_names fn ON fn.id = z.first_name_id
            LEFT JOIN surnames sn ON sn.id = z.surname_id
            LEFT JOIN voters v ON v.citizen_id = c.citizen_id
            WHERE c.contest_id = ?
            ORDER BY c.party_code = 'INVALID', c.votes DESC NULLS LAST, p.name, c.id
            """;

    /**
     * A contest's candidates and, once it's declared, its result.
     *
     * @param previousContestId the constituency's previous declared contest, the share changes are from
     */
    public record Result(List<CandidateDto> candidates, boolean declared, Integer votesCast, Integer majority,
                         Integer previousContestId) {
    }

    /** The contest's candidates, with their votes, shares and the change in share once it's declared. */
    public Result result(int contestId) {
        List<Map<String, Object>> rows = jdbc.queryForList(CANDIDATES_SQL, contestId);
        boolean declared = !rows.isEmpty() && "DECLARED".equals(rows.get(0).get("status"));
        Integer previous = null;
        Map<String, Double> previousShares = Map.of();
        int valid = 0;
        int cast = 0;
        if (declared) {
            for (Map<String, Object> row : rows) {
                int votes = row.get("votes") != null ? ((Number) row.get("votes")).intValue() : 0;
                cast += votes;
                if (!"INVALID".equals(row.get("party_code"))) {
                    valid += votes;
                }
            }
            previous = jdbc.query("""
                    SELECT p.id FROM contests p JOIN elections pe ON pe.id = p.election_id
                    JOIN contests ct ON ct.constituency_id = p.constituency_id AND ct.id = ?
                    JOIN elections e ON e.id = ct.election_id
                    WHERE pe.status = 'DECLARED' AND pe.election_date < e.election_date
                    ORDER BY pe.election_date DESC, p.id DESC LIMIT 1
                    """, rs -> rs.next() ? rs.getInt(1) : null, contestId);
            if (previous != null) {
                previousShares = shares(previous);
            }
        }
        List<CandidateDto> candidates = new ArrayList<>();
        List<Integer> validVotes = new ArrayList<>();
        Map<String, Long> partyCandidates = rows.stream()
                .collect(Collectors.groupingBy(r -> (String) r.get("party_code"), Collectors.counting()));
        for (Map<String, Object> row : rows) {
            String party = (String) row.get("party_code");
            Integer votes = declared && row.get("votes") != null ? ((Number) row.get("votes")).intValue() : null;
            boolean invalid = "INVALID".equals(party);
            Double share = votes != null && !invalid && valid > 0 ? (double) votes / valid : null;
            Double before = partyCandidates.get(party) == 1 ? previousShares.get(party) : null;
            Double change = share != null && previous != null && partyCandidates.get(party) == 1
                    ? share - (before != null ? before : 0.0) : null;
            if (votes != null && !invalid) {
                validVotes.add(votes);
            }
            Object winner = row.get("winner_candidate_id");
            candidates.add(new CandidateDto(((Number) row.get("id")).intValue(), contestId,
                    ((Number) row.get("election_id")).intValue(), (String) row.get("election"),
                    ((Number) row.get("constituency_id")).intValue(), (String) row.get("constituency"), party,
                    (String) row.get("party_name"), (String) row.get("colour"),
                    row.get("citizen_id") != null ? ((Number) row.get("citizen_id")).intValue() : null,
                    row.get("voter_id") != null ? ((Number) row.get("voter_id")).longValue() : null,
                    invalid ? "Spoilt ballots" : (String) row.get("name"), votes, share, change,
                    declared ? row.get("id").equals(winner) : null, (String) row.get("nominated_by")));
        }
        validVotes.sort(Comparator.reverseOrder());
        Integer majority = declared && !validVotes.isEmpty()
                ? validVotes.get(0) - (validVotes.size() > 1 ? validVotes.get(1) : 0) : null;
        return new Result(candidates, declared, declared ? cast : null, majority, previous);
    }

    /** Each party's share of the contest's valid votes, IND only if it had one candidate. */
    private Map<String, Double> shares(int contestId) {
        Map<String, Double> shares = new HashMap<>();
        jdbc.query("""
                SELECT party_code, sum(votes) AS votes, count(*) AS n, sum(sum(votes)) OVER () AS total
                FROM candidates WHERE contest_id = ? AND party_code <> 'INVALID' GROUP BY party_code
                """, rs -> {
            if (rs.getLong("n") == 1 && rs.getLong("total") > 0) {
                shares.put(rs.getString("party_code"), rs.getDouble("votes") / rs.getDouble("total"));
            }
        }, contestId);
        return shares;
    }

    static final String ELIGIBLE_SQL = """
            SELECT c.id FROM citizen c
            JOIN citizen_status cs ON cs.id = c.status_id
            WHERE c.id = ? AND (c.died IS NULL OR c.died > ?) AND cs.code IN ('B', 'N')
              AND (SELECT min(b.date) FROM births b WHERE b.citizen_id = c.id) <= ?::date - INTERVAL '18 years'
            """;

    /**
     * Whether the citizen can vote and stand on the date: alive, at least 18, and a British or naturalised citizen
     * (D4).
     */
    public boolean eligible(int citizenId, LocalDate date) {
        Date d = Date.valueOf(date);
        return !jdbc.queryForList(ELIGIBLE_SQL, Integer.class, citizenId, d, d).isEmpty();
    }

    /**
     * The citizen's voter registration if they can vote in the constituency on the date: eligible, and registered
     * by then at an address in the constituency, null otherwise.
     */
    public Long electorIn(int citizenId, int constituencyId, LocalDate date) {
        if (!eligible(citizenId, date)) {
            return null;
        }
        List<Long> voters = jdbc.queryForList("""
                SELECT v.id FROM voters v JOIN address_constituencies ac ON ac.address_id = v.address_id
                WHERE v.citizen_id = ? AND ac.constituency_id = ? AND v.registration_date <= ?
                """, Long.class, citizenId, constituencyId, Date.valueOf(date));
        return voters.isEmpty() ? null : voters.get(0);
    }

    private static <T> Map<Integer, T> byConstituency(List<T> rows, Function<T, Integer> id) {
        Map<Integer, T> map = new HashMap<>();
        rows.forEach(r -> map.put(id.apply(r), r));
        return map;
    }

    private static MemberDto member(ResultSet rs, int row) throws SQLException {
        return new MemberDto(rs.getInt("constituency_id"), rs.getString("constituency"), rs.getInt("citizen_id"),
                rs.getObject("voter_id", Long.class), rs.getString("name"), rs.getString("party_code"),
                rs.getString("party_name"), rs.getString("colour"), rs.getInt("contest_id"),
                rs.getInt("election_id"), rs.getDate("election_date").toLocalDate(), rs.getBoolean("by_election"));
    }

    private static SeatVacancyDto vacancy(ResultSet rs, int row) throws SQLException {
        Date byElection = rs.getDate("by_election_date");
        return new SeatVacancyDto(rs.getInt("constituency_id"), rs.getString("constituency"),
                rs.getString("party_code"), rs.getDate("vacated_on").toLocalDate(), rs.getString("reason"),
                rs.getObject("by_election_id", Integer.class), byElection != null ? byElection.toLocalDate() : null);
    }
}
