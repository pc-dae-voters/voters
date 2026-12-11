package dae.pc.voters.security;

import java.util.HashSet;
import java.util.Set;

/**
 * The records a user can perform an operation on. National access is to every constituency except the listed ones,
 * and to records that are in no constituency, otherwise access is to the listed constituencies only. Own access is to
 * the user's own records and their children's, see VoterPrincipal.family.
 *
 * @param national      access to every constituency except the listed ones
 * @param constituencies the constituencies excluded from national access, or the only ones accessible
 * @param own           access to the user's own records
 */
public record Access(boolean national, Set<Integer> constituencies, boolean own) {

    public static final Access NONE = new Access(false, Set.of(), false);
    public static final Access ALL = new Access(true, Set.of(), false);
    public static final Access OWN = new Access(false, Set.of(), true);

    public Access {
        constituencies = Set.copyOf(constituencies);
    }

    public static Access allExcept(Set<Integer> excluded) {
        return new Access(true, excluded, false);
    }

    public static Access only(Set<Integer> included) {
        return new Access(false, included, false);
    }

    /**
     * Access to the records either gives access to.
     */
    public Access union(Access other) {
        boolean own = this.own || other.own;
        if (national && other.national) {
            Set<Integer> excluded = new HashSet<>(constituencies);
            excluded.retainAll(other.constituencies);
            return new Access(true, excluded, own);
        }
        if (national || other.national) {
            Access all = national ? this : other;
            Access some = national ? other : this;
            Set<Integer> excluded = new HashSet<>(all.constituencies);
            excluded.removeAll(some.constituencies);
            return new Access(true, excluded, own);
        }
        Set<Integer> included = new HashSet<>(constituencies);
        included.addAll(other.constituencies);
        return new Access(false, included, own);
    }

    public boolean isNone() {
        return !national && constituencies.isEmpty() && !own;
    }

    /**
     * Access to every record, without any restriction.
     */
    public boolean isAll() {
        return national && constituencies.isEmpty();
    }

    /**
     * Whether a record in the constituency is accessible, null for records in no constituency.
     */
    public boolean allows(Integer constituency) {
        if (constituency == null) {
            return national;
        }
        return national != constituencies.contains(constituency);
    }
}
