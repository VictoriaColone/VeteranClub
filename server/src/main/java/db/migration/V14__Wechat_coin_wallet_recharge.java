package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeMap;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V14__Wechat_coin_wallet_recharge extends BaseJavaMigration {
    private static final String TABLE = "wechat_coin_wallet_recharge";
    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context ctx) throws Exception {
        var db = ctx.getConnection();
        var meta = db.getMetaData();
        boolean mysql = "MySQL".equals(meta.getDatabaseProductName());
        String schema = mysql ? null : db.getSchema(), catalog = mysql ? db.getCatalog() : null;
        String table = meta.storesUpperCaseIdentifiers() ? TABLE.toUpperCase(Locale.ROOT) : TABLE;
        boolean exists;
        try (var rows = meta.getTables(catalog,schema,table,new String[]{"TABLE","BASE TABLE"})) { exists = rows.next(); }
        if (!exists) {
            try (var resource = getClass().getResourceAsStream("/db/schema/wechat-coin-wallet-v14.sql"); var ddl = db.createStatement()) {
                String batch = new String(Objects.requireNonNull(resource).readAllBytes(), StandardCharsets.UTF_8);
                for (String sql : batch.split(";")) if (!sql.isBlank()) ddl.execute(sql);
            }
        }
        try (var statement = db.createStatement(); var ignored = statement.executeQuery("SELECT id,user_id,request_hash,app_id,offer_id,openid_cipher,coins,status,channel_order_id,cash_refund_id,created_at FROM " + TABLE + " WHERE 1=0")) {
            // Production uses an independently provisioned table and a DML-only runtime account.
        }
        try (var pk = meta.getPrimaryKeys(catalog,schema,table)) {
            if (!pk.next() || !"id".equalsIgnoreCase(pk.getString("COLUMN_NAME")) || pk.next()) throw new SQLException("Invalid coin recharge primary key");
        }
        try (var fk = meta.getImportedKeys(catalog,schema,table)) {
            if (!fk.next() || !"user_id".equalsIgnoreCase(fk.getString("FKCOLUMN_NAME"))
                    || !"club_user".equalsIgnoreCase(fk.getString("PKTABLE_NAME")) || !"id".equalsIgnoreCase(fk.getString("PKCOLUMN_NAME")) || fk.next()) {
                throw new SQLException("Invalid coin recharge owner foreign key");
            }
        }
        var unique = new HashMap<String,TreeMap<Integer,String>>();
        var all = new HashMap<String,TreeMap<Integer,String>>();
        try (var indexes = meta.getIndexInfo(catalog,schema,table,false,false)) {
            while (indexes.next()) {
                String col = indexes.getString("COLUMN_NAME");
                if (col == null) continue;
                String name = indexes.getString("INDEX_NAME");
                var ordered = all.computeIfAbsent(name,k->new TreeMap<>());
                ordered.put(indexes.getInt("ORDINAL_POSITION"),col.toLowerCase(Locale.ROOT));
                if (!indexes.getBoolean("NON_UNIQUE")) unique.put(name,ordered);
            }
        }
        if (all.values().stream().noneMatch(x->List.copyOf(x.values()).equals(List.of("user_id","created_at","id")))) {
            throw new SQLException("Missing coin recharge history index");
        }
        var columns = unique.values().stream().map(x->List.copyOf(x.values())).toList();
        if (!columns.containsAll(List.of(List.of("user_id","request_hash"),List.of("app_id","channel_order_id"),List.of("app_id","cash_refund_id")))) {
            throw new SQLException("Invalid coin recharge uniqueness constraints");
        }
    }
}
