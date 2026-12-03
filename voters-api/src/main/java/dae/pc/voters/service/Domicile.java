package dae.pc.voters.service;

import dae.pc.voters.entity.Address;
import dae.pc.voters.entity.Birth;
import dae.pc.voters.entity.ConPostcode;
import dae.pc.voters.entity.Constituency;
import dae.pc.voters.entity.Voter;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import java.util.Collection;

/**
 * Predicates for the constituencies addresses and citizens are in, used by the services' access policies, see
 * security.ResourcePolicy. The constituencies are ids, null matches any constituency. The predicates are never NULL,
 * so they can be negated to match records in no constituency, see ResourcePolicy.unplaced.
 * <p>
 * Citizens have no address, a citizen's domicile is their voter registration's address or, if they are not
 * registered, e.g. children, their parents' voter registrations' addresses.
 */
public final class Domicile {

    private Domicile() {
    }

    /**
     * Matches addresses in the constituencies, by their constituency_id or, if that is not set, as the loaders leave
     * it, their postcode's constituency, see AddressService.constituencyOf.
     */
    public static Predicate addressIn(Path<Address> address, Collection<Integer> constituencies, AbstractQuery<?> query,
                                      CriteriaBuilder cb) {
        Path<Constituency> constituency = address.get("constituency");
        Predicate byId = constituencies == null ? cb.isNotNull(constituency)
                : cb.and(cb.isNotNull(constituency), constituency.get("id").in(constituencies));
        Subquery<String> postcodes = query.subquery(String.class);
        Root<ConPostcode> cp = postcodes.from(ConPostcode.class);
        Root<Constituency> c = postcodes.from(Constituency.class);
        postcodes.select(cp.get("postcode")).where(cb.equal(cp.get("conCode"), c.get("code")),
                constituencies == null ? cb.conjunction() : c.get("id").in(constituencies));
        return cb.or(byId, cb.and(cb.isNull(constituency), cb.isNotNull(address.get("postcode")),
                address.get("postcode").in(postcodes)));
    }

    /**
     * Matches citizen ids whose domicile is in the constituencies.
     */
    public static Predicate citizenIn(Expression<Integer> citizenId, Collection<Integer> constituencies,
                                      AbstractQuery<?> query, CriteriaBuilder cb) {
        Subquery<Integer> registered = query.subquery(Integer.class);
        Root<Voter> v = registered.from(Voter.class);
        registered.select(v.get("citizen").get("id"))
                .where(addressIn(v.get("address"), constituencies, registered, cb));

        // Citizens who aren't registered, by their registered parents' addresses
        Subquery<Integer> children = query.subquery(Integer.class);
        Root<Birth> b = children.from(Birth.class);
        Root<Voter> parent = children.from(Voter.class);
        Subquery<Integer> voters = children.subquery(Integer.class);
        voters.select(voters.from(Voter.class).get("citizen").get("id"));
        children.select(b.get("citizen").get("id")).where(
                cb.isNotNull(b.get("citizen")),
                cb.or(cb.equal(parent.get("citizen"), b.get("father")), cb.equal(parent.get("citizen"), b.get("mother"))),
                addressIn(parent.get("address"), constituencies, children, cb),
                cb.not(b.get("citizen").get("id").in(voters)));

        return cb.and(cb.isNotNull(citizenId), cb.or(citizenId.in(registered), citizenId.in(children)));
    }
}
