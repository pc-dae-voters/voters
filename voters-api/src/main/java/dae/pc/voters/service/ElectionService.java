package dae.pc.voters.service;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.dto.ElectionDto;
import dae.pc.voters.dto.MemberDto;
import dae.pc.voters.entity.Election;
import dae.pc.voters.repository.ConstituencyRepository;
import dae.pc.voters.repository.ElectionRepository;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.time.LocalTime;
import java.util.Map;

/**
 * Service for elections, see docs/spec/elections.md section 7.2. Creating an election creates its contests, one per
 * constituency for a NATIONAL election, the constituencyId's for a BY_ELECTION, each with an INVALID candidate for
 * spoilt ballots. A by-election for a seat whose member is still sitting records their resignation, dated today. An
 * election can only be changed or deleted while it's SCHEDULED, its status is changed by the election manager.
 * <p>
 * List filters: q, part of the name, type, status, from and to, the range of election dates, and constituencyId, the
 * elections with a contest in the constituency.
 */
@Service
public class ElectionService extends CrudService<Election, ElectionDto, Integer> {

    private final ConstituencyRepository constituencyRepository;
    private final JdbcTemplate jdbc;
    private final SimClock clock;
    private final ElectionData electionData;
    private final ThreadLocal<Integer> creatingIn = new ThreadLocal<>();

    public ElectionService(ElectionRepository repository, ConstituencyRepository constituencyRepository,
                           JdbcTemplate jdbc, SimClock clock, ElectionData electionData) {
        super(repository, "Election", "elections");
        this.constituencyRepository = constituencyRepository;
        this.jdbc = jdbc;
        this.clock = clock;
        this.electionData = electionData;
    }

    @Override
    protected ElectionDto toDto(Election e) {
        Map<String, Object> contests = jdbc.queryForMap("""
                SELECT count(*) AS n, CASE WHEN count(*) = 1 THEN min(k.id) END AS id,
                       CASE WHEN count(*) = 1 THEN min(k.name) END AS name
                FROM contests ct JOIN constituencies k ON k.id = ct.constituency_id WHERE ct.election_id = ?
                """, e.getId());
        boolean single = "BY_ELECTION".equals(e.getType());
        return new ElectionDto(e.getId(), e.getName(), e.getElectionDate(), e.getType(), e.getStatus(),
                e.getPollsOpen(), e.getPollsClose(), e.getOpenedAt(), e.getClosedAt(), e.getDeclaredAt(),
                e.getCreatedBy(), single && contests.get("id") != null ? ((Number) contests.get("id")).intValue() : null,
                single ? (String) contests.get("name") : null, ((Number) contests.get("n")).intValue());
    }

    @Override
    protected Election newEntity() {
        Election e = new Election();
        e.setStatus("SCHEDULED");
        e.setCreatedBy("admin");
        return e;
    }

    @Override
    public ElectionDto create(ElectionDto dto) {
        creatingIn.set(dto.constituencyId());
        try {
            return super.create(dto);
        } finally {
            creatingIn.remove();
        }
    }

    @Override
    protected void apply(ElectionDto dto, Election e) {
        if (e.getId() != null) {
            requireScheduled(e);
            if (!e.getType().equals(dto.type())) {
                throw new BadRequestException("An election's type can't be changed");
            }
        } else if (dto.type().equals("BY_ELECTION") && dto.constituencyId() == null) {
            throw new BadRequestException("A by-election needs its constituencyId");
        } else if (dto.type().equals("NATIONAL") && dto.constituencyId() != null) {
            throw new BadRequestException("A national election is in every constituency, leave out constituencyId");
        }
        if (!dto.electionDate().isAfter(clock.today())) {
            throw new BadRequestException("The election date must be after today, " + clock.today());
        }
        LocalTime open = dto.pollsOpen() != null ? dto.pollsOpen() : LocalTime.of(7, 0);
        LocalTime close = dto.pollsClose() != null ? dto.pollsClose() : LocalTime.of(22, 0);
        if (!open.isBefore(close)) {
            throw new BadRequestException("The polls must open before they close");
        }
        e.setName(dto.name().trim());
        e.setElectionDate(dto.electionDate());
        e.setType(dto.type());
        e.setPollsOpen(open);
        e.setPollsClose(close);
    }

    @Override
    protected void saved(Election e) {
        Integer existing = jdbc.queryForObject("SELECT count(*) FROM contests WHERE election_id = ?", Integer.class, e.getId());
        if (existing != null && existing > 0) {
            return;
        }
        if (e.getType().equals("NATIONAL")) {
            jdbc.update("INSERT INTO contests (election_id, constituency_id) SELECT ?, id FROM constituencies", e.getId());
        } else {
            createByElection(e, creatingIn.get());
        }
        jdbc.update("""
                INSERT INTO candidates (contest_id, party_code, nominated_by)
                SELECT id, 'INVALID', 'admin' FROM contests WHERE election_id = ?
                """, e.getId());
        electionData.changed();
    }

    private void createByElection(Election e, Integer constituencyId) {
        reference(constituencyRepository, constituencyId, "Constituency");
        Integer pending = jdbc.queryForObject("""
                SELECT count(*) FROM contests ct JOIN elections pe ON pe.id = ct.election_id
                WHERE ct.constituency_id = ? AND pe.status <> 'DECLARED' AND pe.id <> ?
                """, Integer.class, constituencyId, e.getId());
        if (pending != null && pending > 0) {
            throw new ConflictException("Constituency " + constituencyId + " already has an election that hasn't been declared");
        }
        jdbc.update("INSERT INTO contests (election_id, constituency_id) VALUES (?, ?)", e.getId(), constituencyId);
        int linked = jdbc.update("""
                UPDATE vacancies SET by_election_id = ?
                WHERE constituency_id = ? AND filled_on IS NULL AND by_election_id IS NULL
                """, e.getId(), constituencyId);
        MemberDto member = electionData.memberToday(constituencyId);
        if (linked == 0 && member != null) {
            // The member resigns, the seat is vacant from today
            jdbc.update("""
                    INSERT INTO vacancies (constituency_id, member_citizen_id, party_code, contest_id, vacated_on, reason,
                                           by_election_id)
                    VALUES (?, ?, ?, ?, ?, 'RESIGNATION', ?)
                    """, constituencyId, member.citizenId(), member.partyCode(), member.contestId(),
                    Date.valueOf(clock.today()), e.getId());
        }
    }

    @Override
    public void delete(Integer id) {
        Election e = find(id);
        requireScheduled(e);
        // The resignations recorded when the by-election was called, the seat is filled again
        jdbc.update("DELETE FROM vacancies WHERE by_election_id = ? AND reason = 'RESIGNATION'", id);
        super.delete(id);
        electionData.changed();
    }

    private static void requireScheduled(Election e) {
        if (!"SCHEDULED".equals(e.getStatus())) {
            throw new ConflictException("Election " + e.getId() + " is " + e.getStatus()
                    + ", it can only be changed while it's SCHEDULED");
        }
    }

    @Override
    protected Specification<Election> filter(Filters<Election> filters) {
        return filters
                .add(filters.get("q"), q -> (root, query, cb) -> Filters.contains(cb, root.get("name"), q))
                .equal(filters.get("type"), root -> root.get("type"))
                .equal(filters.get("status"), root -> root.get("status"))
                .add(filters.getDate("from"), d -> (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("electionDate"), d))
                .add(filters.getDate("to"), d -> (root, query, cb) -> cb.lessThanOrEqualTo(root.get("electionDate"), d))
                .add(filters.getInt("constituencyId"), id -> (root, query, cb) -> {
                    var sub = query.subquery(Integer.class);
                    var contest = sub.from(dae.pc.voters.entity.Contest.class);
                    sub.select(contest.get("id")).where(cb.equal(contest.get("election"), root),
                            cb.equal(contest.get("constituency").get("id"), id));
                    return cb.exists(sub);
                })
                .build();
    }

    @Override
    protected Sort defaultSort() {
        return Sort.by(Sort.Direction.DESC, "electionDate").and(Sort.by(Sort.Direction.DESC, "id"));
    }
}
