package dae.pc.voters.service;

/**
 * How the changes between two dates are ordered, see AggregateStatisticsService.changes.
 */
public enum ChangesSort {

    /** By the group, the constituency's name or the nation. */
    GROUP,
    /** The largest fall in registered voters first, e.g. which constituencies lost the most voters. */
    NET_VOTER_CHANGE_ASC,
    /** The largest rise in registered voters first. */
    NET_VOTER_CHANGE_DESC
}
