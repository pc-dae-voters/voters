package dae.pc.voters.controller;

import dae.pc.voters.dto.AggregateDto;
import dae.pc.voters.dto.ChangesDto;
import dae.pc.voters.dto.StatisticsDto;
import dae.pc.voters.service.AggregateStatisticsService;
import dae.pc.voters.service.ChangesSort;
import dae.pc.voters.service.StatisticsFilter;
import dae.pc.voters.service.StatisticsGroup;
import dae.pc.voters.service.StatisticsService;
import dae.pc.voters.service.VoterStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * REST controller for the voter register's statistics:
 * <ul>
 *   <li>GET /api/statistics - the row counts for the dashboard</li>
 *   <li>GET /api/statistics/citizens and /api/statistics/voters - counts of citizens or registered voters on a date,
 *   grouped and filtered, see AggregateStatisticsService</li>
 *   <li>GET /api/statistics/changes - births, deaths, registrations and moves between two dates</li>
 * </ul>
 * Every count is of the records in the constituencies the caller can read, see docs/spec/aggregates.md.
 */
@RestController
@CrossOrigin(origins = "*")
@Tag(name = "Statistics", description = "Counts of citizens and voters, in the constituencies the caller can read. "
        + "They answer questions like \"how many registered voters over 65 are there in Scotland?\" or \"which "
        + "constituencies lost the most voters this quarter?\" without listing anyone")
public class StatisticsController {

    private static final String ACCESS = " Only records in the constituencies the caller can read are counted: a "
            + "constituency's officer gets their constituency's numbers, a national role everything. 403 Forbidden if "
            + "the caller can't read any constituency's records, 400 Bad Request for a parameter that isn't valid, "
            + "503 Service Unavailable if the query times out.";

    private final StatisticsService statisticsService;
    private final AggregateStatisticsService aggregates;

    @Autowired
    public StatisticsController(StatisticsService statisticsService, AggregateStatisticsService aggregates) {
        this.statisticsService = statisticsService;
        this.aggregates = aggregates;
    }

    @GetMapping("/api/statistics")
    @Operation(summary = "Row counts of the voter register's tables",
            description = "The number of records of each resource the caller can read, for the dashboard")
    public StatisticsDto statistics() {
        return statisticsService.statistics();
    }

    @GetMapping("/api/statistics/citizens")
    @Operation(summary = "Count citizens alive on a date, grouped and filtered",
            description = "Counts the citizens alive on asOf, the simulation's date by default, grouped by up to two "
                    + "of CONSTITUENCY, NATION, AGE_BAND, SEX, CITIZEN_STATUS and VOTER_STATUS, with optional filters. "
                    + "A citizen's constituency is their voter registration's, or if they aren't registered, e.g. a "
                    + "child, their mother's or father's. Groupings that could give more than 2000 rows are refused, "
                    + "e.g. CONSTITUENCY with AGE_BAND, unless filtered on a constituencyId." + ACCESS)
    @ApiResponse(responseCode = "200", description = "The counts")
    public AggregateDto citizens(
            @Parameter(description = "Up to two groups, e.g. NATION,AGE_BAND. None for a single total")
            @RequestParam(required = false) List<StatisticsGroup> groupBy,
            @Parameter(description = "The date to count on, yyyy-mm-dd, the simulation's date by default. Past dates "
                    + "use births, deaths and registration dates, but people's current addresses")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @Parameter(description = "Only this constituency, by id, see GET /api/constituencies")
            @RequestParam(required = false) Integer constituencyId,
            @Parameter(description = "Only this nation: England, Scotland, Wales or Northern Ireland")
            @RequestParam(required = false) String nation,
            @Parameter(description = "Only citizens this age or older on asOf, in whole years")
            @RequestParam(required = false) Integer minAge,
            @Parameter(description = "Only citizens this age or younger on asOf, in whole years")
            @RequestParam(required = false) Integer maxAge,
            @Parameter(description = "Only this sex, M or F")
            @RequestParam(required = false) String sex,
            @Parameter(description = "Only this citizen status code, e.g. B for British citizen, see GET /api/citizen-statuses")
            @RequestParam(required = false) String citizenStatus,
            @Parameter(description = "Only citizens with this voter registration status on asOf")
            @RequestParam(required = false) VoterStatus voterStatus) {
        return aggregates.count(false, groupBy, asOf,
                filter(constituencyId, nation, minAge, maxAge, sex, citizenStatus, voterStatus));
    }

    @GetMapping("/api/statistics/voters")
    @Operation(summary = "Count registered voters on a date, grouped and filtered",
            description = "Counts the citizens alive and registered to vote on asOf, the simulation's date by default, "
                    + "grouped by up to two of CONSTITUENCY, NATION, AGE_BAND, SEX, CITIZEN_STATUS and VOTER_STATUS "
                    + "(OPEN_REGISTER or EDITED_REGISTER), with optional filters. A voter's constituency is their "
                    + "registered address's. Groupings that could give more than 2000 rows are refused, e.g. "
                    + "CONSTITUENCY with AGE_BAND, unless filtered on a constituencyId." + ACCESS)
    @ApiResponse(responseCode = "200", description = "The counts")
    public AggregateDto voters(
            @Parameter(description = "Up to two groups, e.g. NATION,AGE_BAND. None for a single total")
            @RequestParam(required = false) List<StatisticsGroup> groupBy,
            @Parameter(description = "The date to count on, yyyy-mm-dd, the simulation's date by default. Past dates "
                    + "use deaths and registration dates, but voters' current addresses")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @Parameter(description = "Only this constituency, by id, see GET /api/constituencies")
            @RequestParam(required = false) Integer constituencyId,
            @Parameter(description = "Only this nation: England, Scotland, Wales or Northern Ireland")
            @RequestParam(required = false) String nation,
            @Parameter(description = "Only voters this age or older on asOf, in whole years")
            @RequestParam(required = false) Integer minAge,
            @Parameter(description = "Only voters this age or younger on asOf, in whole years")
            @RequestParam(required = false) Integer maxAge,
            @Parameter(description = "Only this sex, M or F")
            @RequestParam(required = false) String sex,
            @Parameter(description = "Only this citizen status code, e.g. B for British citizen, see GET /api/citizen-statuses")
            @RequestParam(required = false) String citizenStatus,
            @Parameter(description = "Only voters on this register, OPEN_REGISTER or EDITED_REGISTER")
            @RequestParam(required = false) VoterStatus voterStatus) {
        return aggregates.count(true, groupBy, asOf,
                filter(constituencyId, nation, minAge, maxAge, sex, citizenStatus, voterStatus));
    }

    @GetMapping("/api/statistics/changes")
    @Operation(summary = "Births, deaths, voter registrations and moves between two dates",
            description = "For each constituency, or nation, with any change between from and to, inclusive: births "
                    + "and deaths of citizens, new voter registrations, registered voters moving in and out, "
                    + "registrations removed, registered voters who died, and the net change in registered voters. "
                    + "Sort by NET_VOTER_CHANGE_ASC with a limit, e.g. 10, for the constituencies that lost the most "
                    + "voters. Births and deaths need read access to citizens, the others to voters, a count the "
                    + "caller can't read is null. Registrations and moves are recorded from when the database was "
                    + "upgraded to record them, see docs/spec/aggregates.md." + ACCESS)
    @ApiResponse(responseCode = "200", description = "The changes")
    public ChangesDto changes(
            @Parameter(description = "The first day of the period, yyyy-mm-dd, inclusive", required = true)
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "The last day of the period, yyyy-mm-dd, inclusive, the simulation's date by default")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @Parameter(description = "CONSTITUENCY, the default, or NATION")
            @RequestParam(required = false) StatisticsGroup groupBy,
            @Parameter(description = "Only this constituency, by id")
            @RequestParam(required = false) Integer constituencyId,
            @Parameter(description = "Only this nation: England, Scotland, Wales or Northern Ireland")
            @RequestParam(required = false) String nation,
            @Parameter(description = "The rows' order, GROUP, by name, by default")
            @RequestParam(required = false) ChangesSort sort,
            @Parameter(description = "The most rows to return, after sorting, 1 to 2000, all by default")
            @RequestParam(required = false) Integer limit) {
        return aggregates.changes(from, to, groupBy, constituencyId, nation, sort, limit);
    }

    private static StatisticsFilter filter(Integer constituencyId, String nation, Integer minAge, Integer maxAge,
                                           String sex, String citizenStatus, VoterStatus voterStatus) {
        return new StatisticsFilter(constituencyId, blank(nation), minAge, maxAge,
                blank(sex), blank(citizenStatus), voterStatus);
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
