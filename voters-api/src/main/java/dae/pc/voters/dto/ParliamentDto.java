package dae.pc.voters.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * The House of Commons on a date, see docs/spec/elections.md section 11.
 */
public record ParliamentDto(
        LocalDate asOf,
        int seats,
        int majorityNeeded,
        String government,
        boolean hung,
        int workingMajority,
        int vacant,
        Integer compareTo,
        String compareToName,
        List<Party> parties,
        List<MemberDto> members,
        List<SeatVacancyDto> vacancies
) {
    /**
     * A party's seats, and the change since the comparison election.
     */
    public record Party(String code, String name, String colour, boolean abstains, int seats, int change) {
    }
}
