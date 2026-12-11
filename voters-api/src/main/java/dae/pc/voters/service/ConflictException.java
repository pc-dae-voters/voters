package dae.pc.voters.service;

/**
 * A request that conflicts with the record's state, e.g. changing an election that has opened, 409 Conflict.
 */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
