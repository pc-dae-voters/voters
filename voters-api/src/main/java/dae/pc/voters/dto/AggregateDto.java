package dae.pc.voters.dto;

import dae.pc.voters.service.StatisticsGroup;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Counts of citizens or registered voters on a date, grouped, see service.AggregateStatisticsService.
 */
@Schema(description = "Counts of citizens or registered voters on a date, in the constituencies the caller can read")
public record AggregateDto(
        @Schema(description = "What was counted: citizens, or voters, citizens registered to vote", example = "voters")
        String counted,
        @Schema(description = "The date the counts are for, the simulation's date by default")
        LocalDate asOf,
        @Schema(description = "What the rows are grouped by, empty for a single total")
        List<StatisticsGroup> groupBy,
        @Schema(description = "The filters applied, by parameter name")
        Map<String, Object> filters,
        @Schema(description = "The sum of the rows' counts")
        long total,
        @Schema(description = "A row per group, ordered by the groups' values")
        List<Row> rows
) {

    @Schema(description = "A group's count")
    public record Row(
            @Schema(description = "The group's values, by field: constituencyId and constituency (its name), nation, "
                    + "ageBand, sex, citizenStatus or voterStatus. A null value is unknown, e.g. citizens in no "
                    + "constituency or without a birth record",
                    example = "{\"nation\": \"Scotland\", \"ageBand\": \"65-74\"}")
            Map<String, Object> group,
            @Schema(description = "The number of citizens or voters in the group")
            long count
    ) {
    }
}
