package dae.pc.voters.repository;

import dae.pc.voters.entity.User;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Repository for User entity operations.
 */
@Repository
public interface UserRepository extends BaseRepository<User, Integer> {

    Optional<User> findByUsername(String username);

    Optional<User> findByCitizenId(Integer citizenId);

    /**
     * The ids of the real people's users, users.real_person, which load-test-people.py sets. The entity doesn't map
     * the column, so the API still works on a database bin/upgrade-db.sh hasn't added it to yet.
     */
    @Query(value = "SELECT id FROM users WHERE real_person ORDER BY id", nativeQuery = true)
    List<Integer> findRealPersonIds();

    /**
     * Sets the real people's password hash to the given one, if it differs, incrementing their token version, which
     * signs them out everywhere, and returns how many it changed.
     */
    @Modifying
    @Query(value = "UPDATE users SET password = :hash, token_version = token_version + 1 "
            + "WHERE real_person AND password <> :hash", nativeQuery = true)
    int setRealPeoplesPassword(@Param("hash") String hash);
}
