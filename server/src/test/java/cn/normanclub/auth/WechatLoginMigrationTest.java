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

class WechatLoginMigrationTest {
    @Test
    void dmlOnlyAccountCanRegisterPreinstalledStateSchema() throws Exception {
        String url = "jdbc:h2:mem:wechat_migration_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
        try (var admin = DriverManager.getConnection(url, "sa", ""); var sql = admin.createStatement()) {
            Flyway.configure().dataSource(new SingleConnectionDataSource(admin, true)).target("10").load().migrate();
            try (var migration = getClass().getResourceAsStream("/db/schema/wechat-login-v11.sql")) {
                sql.execute(new String(Objects.requireNonNull(migration).readAllBytes(), StandardCharsets.UTF_8));
            }
            sql.execute("CREATE USER runtime_app PASSWORD 'local-test'");
            sql.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON flyway_schema_history, wechat_login_state TO runtime_app");
            try (var runtime = DriverManager.getConnection(url, "runtime_app", "local-test"); var restricted = runtime.createStatement()) {
                assertThrows(SQLException.class, () -> restricted.execute("CREATE TABLE forbidden (id BIGINT)"));
                var flyway = Flyway.configure().dataSource(new SingleConnectionDataSource(runtime, true)).target("11").load();
                assertEquals(1, flyway.migrate().migrationsExecuted);
                assertEquals(0, flyway.migrate().migrationsExecuted);
            }
        }
    }
}
