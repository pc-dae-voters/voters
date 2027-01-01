package dae.pc.voters.service;

/**
 * Whether a citizen is registered to vote on a date, and on which register, for the aggregate statistics.
 */
public enum VoterStatus {

    /** Not registered to vote. */
    NOT_REGISTERED,
    /** Registered, on the open register, which anyone can buy. */
    OPEN_REGISTER,
    /** Registered, on the full register only, having opted out of the open register. */
    EDITED_REGISTER
}
