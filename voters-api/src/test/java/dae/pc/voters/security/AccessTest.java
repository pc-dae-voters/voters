package dae.pc.voters.security;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AccessTest {

    @Test
    void unionOfConstituenciesIsBoth() {
        Access access = Access.only(Set.of(1, 2)).union(Access.only(Set.of(2, 3)));
        assertThat(access).isEqualTo(Access.only(Set.of(1, 2, 3)));
        assertThat(access.allows(3)).isTrue();
        assertThat(access.allows(4)).isFalse();
        assertThat(access.allows(null)).isFalse();
    }

    @Test
    void unionOfNationalAccessExcludesWhatBothExclude() {
        Access access = Access.allExcept(Set.of(1, 2)).union(Access.allExcept(Set.of(2, 3)));
        assertThat(access).isEqualTo(Access.allExcept(Set.of(2)));
        assertThat(access.allows(1)).isTrue();
        assertThat(access.allows(2)).isFalse();
        assertThat(access.allows(null)).isTrue();
    }

    @Test
    void unionOfNationalAndConstituencyAccessIncludesTheConstituencies() {
        Access access = Access.allExcept(Set.of(1, 2)).union(Access.only(Set.of(2, 5)));
        assertThat(access).isEqualTo(Access.allExcept(Set.of(1)));
        assertThat(Access.only(Set.of(2, 5)).union(Access.allExcept(Set.of(1, 2)))).isEqualTo(access);
    }

    @Test
    void ownAccessIsKept() {
        assertThat(Access.OWN.union(Access.only(Set.of(1)))).isEqualTo(new Access(false, Set.of(1), true));
        assertThat(Access.NONE.isNone()).isTrue();
        assertThat(Access.OWN.isNone()).isFalse();
        assertThat(Access.ALL.isAll()).isTrue();
        assertThat(Access.allExcept(Set.of(1)).isAll()).isFalse();
    }
}
