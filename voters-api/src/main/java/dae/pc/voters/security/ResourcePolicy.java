package dae.pc.voters.security;

import org.springframework.data.jpa.domain.Specification;

import java.util.Set;

/**
 * How a resource's records relate to constituencies and citizens, used to restrict them to the ones a user can access,
 * see AccessControl.restriction. A record can be in several constituencies, e.g. a marriage is in both partners'
 * constituencies, it is accessible if any of them is.
 *
 * @param <E> the resource's entity
 */
public interface ResourcePolicy<E> {

    /**
     * For resources whose records are in no constituency, e.g. countries, which only national access applies to.
     */
    static <E> ResourcePolicy<E> national() {
        return constituencies -> (root, query, cb) -> cb.disjunction();
    }

    /**
     * Matches the records in any of the constituencies, by id, or, if null, in any constituency at all.
     */
    Specification<E> in(Set<Integer> constituencies);

    /**
     * Matches the records that are in no constituency, which national access applies to.
     */
    default Specification<E> unplaced() {
        return Specification.not(in(null));
    }

    /**
     * Matches the records that belong to one of the citizens, their own records, none by default.
     */
    default Specification<E> own(Set<Integer> citizenIds) {
        return (root, query, cb) -> cb.disjunction();
    }

    /**
     * Matches the records every user who can read constituencies can read, e.g. candidates' voter registrations (D11),
     * null, none, by default.
     */
    default Specification<E> publicRecords() {
        return null;
    }
}
