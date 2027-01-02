package dae.pc.voters.security;

import dae.pc.voters.repository.UserRepository;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The chat scope and users.real_person on a real PostgreSQL, with the schema bin/create-tables.sh creates from
 * db/*.sql, and on a database loaded before them, brought up to date as bin/upgrade-db.sh does, with
 * db/upgrade-columns.sql and db/extras.sql. And UserRepository's SQL for the real people.
 */
class UsersDatabaseTest {

    private static final Path DB = Path.of("..", "db");

    private static EmbeddedPostgres postgres;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void createDatabase() throws Exception {
        postgres = EmbeddedPostgres.builder().start();
        jdbc = new JdbcTemplate(postgres.getPostgresDatabase());
        for (String file : sqlFiles()) {
            run(file);
        }
    }

    @AfterAll
    static void stop() throws IOException {
        if (postgres != null) {
            postgres.close();
        }
    }

    private static void run(String file) throws IOException {
        jdbc.execute(Files.readString(DB.resolve(file)));
    }

    // The SQL files in the order bin/create-tables.sh runs them, see AggregateStatisticsDatabaseTest
    private static List<String> sqlFiles() throws IOException {
        String script = Files.readString(Path.of("..", "bin", "create-tables.sh"));
        Matcher all = Pattern.compile("# Use all tables in dependency order\\s+SQL_FILES=\\(([^)]*)\\)").matcher(script);
        assertThat(all.find()).as("bin/create-tables.sh's list of SQL files").isTrue();
        List<String> files = new ArrayList<>();
        Matcher file = Pattern.compile("\"([\\w-]+\\.sql)\"").matcher(all.group(1));
        while (file.find()) {
            files.add(file.group(1));
        }
        assertThat(files).contains("users.sql", "scopes.sql", "extras.sql");
        return files;
    }

    private static void assertChatScope() {
        Map<String, Object> chat = jdbc.queryForMap(
                "SELECT constituency_scoped, default_role_id, resources::text AS resources FROM scopes WHERE name = 'chat'");
        assertThat(chat.get("constituency_scoped")).isEqualTo(false);
        assertThat(chat.get("default_role_id")).isNull();
        assertThat(chat.get("resources")).isEqualTo("{\"chat\": [\"READ\"]}");
    }

    private static String sql(String method) throws NoSuchMethodException {
        for (var m : UserRepository.class.getMethods()) {
            if (m.getName().equals(method)) {
                return m.getAnnotation(Query.class).value().replace(":hash", "?");
            }
        }
        throw new NoSuchMethodException(method);
    }

    @Test
    void aNewDatabaseHasTheChatScopeAndTheRealPersonColumn() {
        assertChatScope();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns "
                + "WHERE table_name = 'users' AND column_name = 'real_person'", Integer.class)).isEqualTo(1);
    }

    @Test
    void theUpgradeAddsThemToALoadedDatabase() throws Exception {
        // A database loaded before them
        jdbc.execute("ALTER TABLE users DROP COLUMN real_person; DELETE FROM scopes WHERE name = 'chat'");

        run("upgrade-columns.sql");
        run("extras.sql");
        // It can be run again
        run("upgrade-columns.sql");
        run("extras.sql");

        assertChatScope();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM scopes WHERE name = 'chat'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT column_default FROM information_schema.columns "
                + "WHERE table_name = 'users' AND column_name = 'real_person'", String.class)).isEqualTo("false");
    }

    @Test
    void onlyTheRealPeoplesPasswordsFollowTheAdministrators() throws Exception {
        jdbc.execute("""
                DELETE FROM users;
                INSERT INTO users (id, username, password, real_person) VALUES
                    (901, 'admin', 'admin-hash', FALSE), (902, 'paul.carlton', 'old', TRUE),
                    (903, 'paula.carlton', 'admin-hash', TRUE), (904, '12345', 'password-12345', FALSE);
                """);

        assertThat(jdbc.update(sql("setRealPeoplesPassword"), "admin-hash", "admin-hash")).isEqualTo(1);
        assertThat(jdbc.queryForList(sql("findRealPersonIds"), Integer.class)).containsExactly(902, 903);
        assertThat(jdbc.queryForList("SELECT username || ' ' || password || ' ' || token_version FROM users ORDER BY id",
                String.class)).containsExactly("admin admin-hash 0", "paul.carlton admin-hash 1",
                "paula.carlton admin-hash 0", "12345 password-12345 0");
        // Nothing changes once they match
        assertThat(jdbc.update(sql("setRealPeoplesPassword"), "admin-hash", "admin-hash")).isZero();
    }
}
