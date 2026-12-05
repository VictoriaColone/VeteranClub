package cn.normanclub;

import java.nio.file.*;
import java.sql.*;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UserIdentityMigrationTest {
    @Test void administratorPreparedSchemaDoesNotRequireRepeatedDdlOrInventIdentityData()throws Exception{
        String url="jdbc:h2:mem:identity_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try(Connection db=DriverManager.getConnection(url,"sa","");Statement sql=db.createStatement()){
            var source=new org.springframework.jdbc.datasource.SingleConnectionDataSource(db,true);
            Flyway.configure().dataSource(source).target("7").load().migrate();
            sql.execute("INSERT INTO club_user(id,name,created_at) VALUES('legacy','测试用户',1),('other','其他用户',1)");
            String ddl=Files.readString(Path.of("../deploy/rds/user-identity-v8.sql")).replaceAll("(?m)^--.*$","");
            for(String statement:ddl.split(";"))if(!statement.isBlank())sql.execute(statement);
            assertEquals(1,Flyway.configure().dataSource(source).target("8").load().migrate().migrationsExecuted);
            assertEquals(0,Flyway.configure().dataSource(source).target("8").load().migrate().migrationsExecuted);
            try(ResultSet row=sql.executeQuery("SELECT identity_submitted_at,id_number_hash,password_hash,closed_at FROM club_user WHERE id='legacy'")){
                assertTrue(row.next());for(int i=1;i<=4;i++)assertNull(row.getObject(i));
            }
            sql.execute("UPDATE club_user SET id_number_hash='synthetic-hash' WHERE id='legacy'");
            assertThrows(SQLException.class,()->sql.execute("UPDATE club_user SET id_number_hash='synthetic-hash' WHERE id='other'"));
        }
    }

    @Test void v11KeepsLegacyHashUniqueWhileAllowingMultipleEncryptedEntriesWithoutHashes() throws Exception {
        String url = "jdbc:h2:mem:identity_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
        try (var db = DriverManager.getConnection(url,"sa", ""); var sql = db.createStatement()) {
            var source = new org.springframework.jdbc.datasource.SingleConnectionDataSource(db, true);
            Flyway.configure().dataSource(source).target("11").load().migrate();
            sql.execute("""
                    INSERT INTO club_user(id, name, created_at, real_name_cipher, id_number_cipher, id_number_hash,
                                          identity_submitted_at, identity_consent_version)
                    VALUES ('legacy', 'Legacy', 1, 'name-cipher', 'number-cipher', 'legacy-hash', 2, '2026-10-31'),
                           ('first', 'First', 1, 'name-cipher-1', 'number-cipher-1', NULL, 3, '2026-12-05'),
                           ('second', 'Second', 1, 'name-cipher-2', 'number-cipher-2', NULL, 4, '2026-12-05')
                    """);
            assertThrows(SQLException.class, () -> sql.execute("UPDATE club_user SET id_number_hash='legacy-hash' WHERE id='second'"));
            try (var row = sql.executeQuery("SELECT COUNT(*) FROM club_user WHERE identity_submitted_at IS NOT NULL AND id_number_hash IS NULL")) {
                assertTrue(row.next());
                assertEquals(2, row.getInt(1));
            }
            try (var row = sql.executeQuery("""
                    SELECT real_name_cipher, id_number_cipher, id_number_hash, identity_submitted_at,
                           identity_consent_version FROM club_user WHERE id='legacy'
                    """)) {
                assertTrue(row.next());
                assertEquals("name-cipher", row.getString("real_name_cipher"));
                assertEquals("number-cipher", row.getString("id_number_cipher"));
                assertEquals("legacy-hash", row.getString("id_number_hash"));
                assertEquals(2L, row.getLong("identity_submitted_at"));
                assertEquals("2026-10-31", row.getString("identity_consent_version"));
            }
        }
    }
}
