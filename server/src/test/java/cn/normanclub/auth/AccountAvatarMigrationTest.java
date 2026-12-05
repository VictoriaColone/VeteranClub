package cn.normanclub.auth;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.junit.jupiter.api.Assertions.*;

class AccountAvatarMigrationTest {
    @Test void dmlAccountCanRegisterPrebuiltAvatarTableWithExistingUsers() throws Exception {
        String url = "jdbc:h2:mem:account_avatar_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
        try (var admin = DriverManager.getConnection(url,"sa",""); var sql = admin.createStatement()) {
            Flyway.configure().dataSource(new SingleConnectionDataSource(admin,true)).target("11").load().migrate();
            sql.execute("INSERT INTO club_user(id,name,created_at) VALUES('old-user','旧用户',1)");
            try (var ddl = getClass().getResourceAsStream("/db/schema/account-avatars-v12.sql")) {
                sql.execute(new String(Objects.requireNonNull(ddl).readAllBytes(),StandardCharsets.UTF_8));
            }
            sql.execute("CREATE USER avatar_runtime PASSWORD 'synthetic'");
            sql.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON flyway_schema_history, account_avatar TO avatar_runtime");
            try (var runtime = DriverManager.getConnection(url,"avatar_runtime","synthetic"); var dml = runtime.createStatement()) {
                assertThrows(SQLException.class,()->dml.execute("CREATE TABLE forbidden (id BIGINT)"));
                var flyway = Flyway.configure().dataSource(new SingleConnectionDataSource(runtime,true)).target("12").load();
                assertEquals(1,flyway.migrate().migrationsExecuted);
                assertEquals(0,flyway.migrate().migrationsExecuted);
                assertEquals(1,dml.executeUpdate("INSERT INTO account_avatar(user_id) VALUES('old-user')"));
                assertThrows(SQLException.class,()->dml.executeUpdate("INSERT INTO account_avatar(user_id) VALUES('not-a-user')"));
            }
        }
    }
}
