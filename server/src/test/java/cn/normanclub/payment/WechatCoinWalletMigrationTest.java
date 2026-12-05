package cn.normanclub.payment;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.Objects;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WechatCoinWalletMigrationTest {
    @Test void acceptsPreprovisionedTableAndRejectsMissingIdempotencyConstraint() throws Exception {
        for (boolean valid : new boolean[]{true,false}) {
            String url="jdbc:h2:mem:coin_migration_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
            Flyway.configure().dataSource(url,"sa","").target("13").load().migrate();
            try (var db=DriverManager.getConnection(url,"sa",""); var sql=db.createStatement();
                 var in=getClass().getResourceAsStream("/db/schema/wechat-coin-wallet-v14.sql")) {
                for (String ddl:new String(Objects.requireNonNull(in).readAllBytes(),StandardCharsets.UTF_8).split(";")) {
                    if (!ddl.isBlank()) sql.execute(ddl);
                }
                if (!valid) sql.execute("ALTER TABLE wechat_coin_wallet_recharge DROP CONSTRAINT uq_coin_wallet_request");
                var flyway=Flyway.configure().dataSource(url,"sa","").target("14").load();
                if (valid) {
                    assertEquals(1,flyway.migrate().migrationsExecuted);
                    assertEquals(0,flyway.migrate().migrationsExecuted);
                } else assertThrows(FlywayException.class,flyway::migrate);
            }
        }
    }
}
