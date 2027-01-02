package dae.pc.voters.service;

/**
 * What the aggregate statistics can be grouped by, see AggregateStatisticsService. The maximum is the most groups each
 * can give, including the group for an unknown value, e.g. citizens in no constituency, used to reject groupings that
 * would give more rows than AggregateStatisticsService.MAX_GROUPS before running them.
 */
public enum StatisticsGroup {

    /** The constituency, by its id, with its name, about 650, and citizens in no constituency. */
    CONSTITUENCY("constituencyId", 660),
    /** The constituency's nation, England, Scotland, Wales or Northern Ireland. */
    NATION("nation", 6),
    /** The age on the asOf date, in the bands of AgeBand. */
    AGE_BAND("ageBand", AgeBand.values().length + 1),
    /** The citizen's sex, M or F. */
    SEX("sex", 3),
    /** The citizen status's code, e.g. B for British citizen, see the citizen_status table. */
    CITIZEN_STATUS("citizenStatus", 12),
    /** Whether and how the citizen is registered to vote, see VoterStatus. */
    VOTER_STATUS("voterStatus", VoterStatus.values().length);

    private final String key;
    private final int maxValues;

    StatisticsGroup(String key, int maxValues) {
        this.key = key;
        this.maxValues = maxValues;
    }

    /** The field the group's value has in a row's group, e.g. ageBand. */
    public String key() {
        return key;
    }

    public int maxValues() {
        return maxValues;
    }
}
