package dae.pc.voters.dto;

import dae.pc.voters.service.StatisticsGroup;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * The changes to the population and the voter register between two dates, by constituency or nation, see
 * service.AggregateStatisticsService.changes.
 */
@Schema(description = "Births, deaths, registrations and moves between two dates, in the constituencies the caller can read")
public record ChangesDto(
        @Schema(description = "The first day of the period, inclusive")
        LocalDate from,
        @Schema(description = "The last day of the period, inclusive")
        LocalDate to,
        @Schema(description = "What the rows are grouped by, CONSTITUENCY or NATION")
        StatisticsGroup groupBy,
        @Schema(description = "The filters applied, by parameter name")
        Map<String, Object> filters,
        @Schema(description = "The sums of all the groups' changes, before sort and limit. Moves between two groups "
                + "count as a move out of one and into the other")
        Counts totals,
        @Schema(description = "A row per group that had any change")
        List<Row> rows
) {

    @Schema(description = "The changes in a group. A count is null when the caller can't read the records it counts: "
            + "births and deaths need read access to citizens, the others to voters")
    public record Counts(
            @Schema(description = "Citizens born in the period, by their domicile, see docs/spec/aggregates.md")
            Long births,
            @Schema(description = "Citizens who died in the period, by their domicile")
            Long deaths,
            @Schema(description = "New voter registrations in the period, by the registration's constituency")
            Long registrations,
            @Schema(description = "Registered voters who moved into the group from another one in the period")
            Long movesIn,
            @Schema(description = "Registered voters who moved out of the group to another one in the period")
            Long movesOut,
            @Schema(description = "Voter registrations deleted in the period")
            Long removals,
            @Schema(description = "Voters who died in the period, registered the day before they died")
            Long voterDeaths,
            @Schema(description = "The change in living registered voters: registrations + movesIn - movesOut - "
                    + "removals - voterDeaths, except that a voter removed after they died is only counted once, in "
                    + "voterDeaths")
            Long netVoterChange
    ) {
    }

    @Schema(description = "A group's changes")
    public record Row(
            @Schema(description = "The group's values: constituencyId and constituency (its name), or nation. A null "
                    + "value is records in no constituency")
            Map<String, Object> group,
            @Schema(description = "The group's changes")
            Counts changes
    ) {
    }
}
