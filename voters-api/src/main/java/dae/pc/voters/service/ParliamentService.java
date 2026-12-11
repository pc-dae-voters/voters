package dae.pc.voters.service;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.dto.HistoryPointDto;
import dae.pc.voters.dto.MemberDto;
import dae.pc.voters.dto.ParliamentDto;
import dae.pc.voters.dto.SeatVacancyDto;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.util.*;

/**
 * The House of Commons on a date, see docs/spec/elections.md section 11: the members, vacant seats, the seats by party
 * and the change since an election, the government and its working majority.
 */
@Service
@Transactional(readOnly = true)
public class ParliamentService {

    private static final String SPEAKER = "SPK";
    private static final int MAX_HISTORY = 500;

    private record PartyInfo(String code, String name, String colour, boolean abstains) {
    }

    private final JdbcTemplate jdbc;
    private final ElectionData electionData;
    private final SimClock clock;

    public ParliamentService(JdbcTemplate jdbc, ElectionData electionData, SimClock clock) {
        this.jdbc = jdbc;
        this.electionData = electionData;
        this.clock = clock;
    }

    /**
     * @param date      the date, today by default
     * @param compareTo the election the change is since, by default the latest NATIONAL election declared by the date
     */
    public ParliamentDto parliament(LocalDate date, Integer compareTo) {
        LocalDate asOf = date != null ? date : clock.today();
        List<MemberDto> members = electionData.members(asOf);
        List<SeatVacancyDto> vacancies = electionData.vacancies(asOf);
        Map<String, PartyInfo> parties = parties();

        Map<String, Object> comparison = compareTo != null
                ? jdbc.queryForList("""
                    SELECT id, name, COALESCE(declared_at::date, election_date) AS declared FROM elections
                    WHERE id = ? AND status = 'DECLARED'""", compareTo).stream().findFirst()
                    .orElseThrow(() -> new BadRequestException("Election " + compareTo + " doesn't exist or hasn't been declared"))
                : jdbc.queryForList("""
                    SELECT id, name, COALESCE(declared_at::date, election_date) AS declared FROM elections
                    WHERE type = 'NATIONAL' AND status = 'DECLARED' AND COALESCE(declared_at::date, election_date) <= ?
                    ORDER BY election_date DESC LIMIT 1""", Date.valueOf(asOf)).stream().findFirst().orElse(null);
        Map<String, Integer> before = comparison != null
                ? seats(electionData.members(((Date) comparison.get("declared")).toLocalDate())) : Map.of();

        Map<String, Integer> now = seats(members);
        int total = members.size() + vacancies.size();
        int speaker = now.getOrDefault(SPEAKER, 0);
        int abstainers = now.entrySet().stream()
                .filter(e -> parties.containsKey(e.getKey()) && parties.get(e.getKey()).abstains())
                .mapToInt(Map.Entry::getValue).sum();
        String government = now.entrySet().stream().filter(e -> !e.getKey().equals(SPEAKER))
                .max(Comparator.comparing((Map.Entry<String, Integer> e) -> e.getValue())
                        .thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
                .map(Map.Entry::getKey).orElse(null);
        int governmentSeats = government != null ? now.get(government) : 0;
        int majorityNeeded = total / 2 + 1;
        int workingMajority = governmentSeats - (total - speaker - abstainers - vacancies.size() - governmentSeats);

        Set<String> codes = new HashSet<>(now.keySet());
        codes.addAll(before.keySet());
        List<ParliamentDto.Party> partyRows = codes.stream().map(code -> {
            PartyInfo p = parties.getOrDefault(code, new PartyInfo(code, code, "#999999", false));
            int seats = now.getOrDefault(code, 0);
            return new ParliamentDto.Party(code, p.name(), p.colour(), p.abstains(), seats,
                    comparison != null ? seats - before.getOrDefault(code, 0) : 0);
        }).sorted(Comparator.comparingInt(ParliamentDto.Party::seats).reversed()
                .thenComparing(ParliamentDto.Party::name)).toList();

        return new ParliamentDto(asOf, total, majorityNeeded, government, governmentSeats < majorityNeeded,
                workingMajority, vacancies.size(), comparison != null ? ((Number) comparison.get("id")).intValue() : null,
                comparison != null ? (String) comparison.get("name") : null, partyRows, members, vacancies);
    }

    /**
     * The seats by party at the start of the range and at each declaration and vacancy in it.
     */
    public List<HistoryPointDto> history(LocalDate from, LocalDate to) {
        LocalDate end = to != null ? to : clock.today();
        LocalDate start = from != null ? from : jdbc.queryForObject(
                "SELECT COALESCE(min(election_date), ?) FROM elections WHERE status = 'DECLARED'", LocalDate.class,
                Date.valueOf(end));
        if (start.isAfter(end)) {
            throw new BadRequestException("from must not be after to");
        }
        TreeMap<LocalDate, List<String>> events = new TreeMap<>();
        events.put(start, new ArrayList<>());
        jdbc.query("""
                SELECT COALESCE(declared_at::date, election_date) AS d, name FROM elections
                WHERE status = 'DECLARED' AND COALESCE(declared_at::date, election_date) BETWEEN ? AND ?
                """, rs -> {
            events.computeIfAbsent(rs.getDate("d").toLocalDate(), d -> new ArrayList<>()).add(rs.getString("name"));
        }, Date.valueOf(start), Date.valueOf(end));
        jdbc.query("""
                SELECT v.vacated_on AS d, k.name FROM vacancies v JOIN constituencies k ON k.id = v.constituency_id
                WHERE v.vacated_on BETWEEN ? AND ?
                """, rs -> {
            events.computeIfAbsent(rs.getDate("d").toLocalDate(), d -> new ArrayList<>()).add("Vacancy: " + rs.getString("name"));
        }, Date.valueOf(start), Date.valueOf(end));
        List<HistoryPointDto> points = new ArrayList<>();
        for (var e : events.entrySet()) {
            if (points.size() >= MAX_HISTORY) {
                break;
            }
            points.add(new HistoryPointDto(e.getKey(), String.join(", ", e.getValue()),
                    new TreeMap<>(seats(electionData.members(e.getKey()))), electionData.vacancies(e.getKey()).size()));
        }
        return points;
    }

    private static Map<String, Integer> seats(List<MemberDto> members) {
        Map<String, Integer> seats = new HashMap<>();
        members.forEach(m -> seats.merge(m.partyCode(), 1, Integer::sum));
        return seats;
    }

    private Map<String, PartyInfo> parties() {
        Map<String, PartyInfo> parties = new HashMap<>();
        jdbc.query("SELECT code, name, colour, abstains FROM parties", rs -> {
            parties.put(rs.getString("code"), new PartyInfo(rs.getString("code"), rs.getString("name"),
                    rs.getString("colour"), rs.getBoolean("abstains")));
        });
        return parties;
    }
}
