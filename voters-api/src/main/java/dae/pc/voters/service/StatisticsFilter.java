package dae.pc.voters.service;

/**
 * Filters on the records the aggregate statistics count, see AggregateStatisticsService, null for none.
 *
 * @param constituencyId only this constituency
 * @param nation         only this nation, as constituencies.nation has it, matched ignoring case
 * @param minAge         only this age or older on the date counted, in whole years
 * @param maxAge         only this age or younger
 * @param sex            M or F
 * @param citizenStatus  a citizen_status code, matched ignoring case
 * @param voterStatus    whether and how registered to vote on the date counted
 */
public record StatisticsFilter(Integer constituencyId, String nation, Integer minAge, Integer maxAge, String sex,
                               String citizenStatus, VoterStatus voterStatus) {

    public static final StatisticsFilter NONE = new StatisticsFilter(null, null, null, null, null, null, null);
}
