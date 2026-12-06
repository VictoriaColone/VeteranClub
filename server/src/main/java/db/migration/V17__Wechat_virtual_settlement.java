package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import static java.util.Map.entry;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V17__Wechat_virtual_settlement extends BaseJavaMigration {
    private static final String RECEIPT = "wechat_virtual_settlement_receipt";
    private static final String ALLOCATION = "wechat_virtual_settlement_allocation";

    // Positive sizes describe VARCHAR columns. Zero describes a signed BIGINT.
    private static final Map<String,Integer> RECEIPT_COLUMNS = Map.ofEntries(
        entry("id",48),entry("source_id",48),entry("reference",120),entry("app_id",32),entry("offer_id",64),entry("payer_scope",64),
        entry("amount",0),entry("allocated",0),entry("paid_at",0),entry("settled_at",0),entry("recorded_by",48),entry("recorded_at",0));
    private static final Map<String,Integer> ALLOCATION_COLUMNS = Map.of(
        "order_id",48,"receipt_id",48,"amount",0,"released_by",48,"released_at",0);
    private static final Map<String,List<String>> CHECKS = Map.of(
        "ck_virtual_settlement_capacity",List.of("allocated<=amount","allocated>=0","amount>0"),
        "ck_virtual_settlement_receipt_time",List.of("paid_at>0","recorded_at>=settled_at","settled_at>=paid_at"),
        "ck_virtual_settlement_allocation_amount",List.of("amount>0"),
        "ck_virtual_settlement_release_time",List.of("released_at>0"));

    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws Exception {
        Connection db = context.getConnection();
        DatabaseMetaData metadata = db.getMetaData();
        boolean mysql = "MySQL".equals(metadata.getDatabaseProductName());
        String catalog = mysql ? db.getCatalog() : null;
        String schema = mysql ? null : db.getSchema();
        String tableSchema = mysql ? catalog : schema;
        boolean receiptExists = tableExists(db,tableSchema,RECEIPT,mysql);
        boolean allocationExists = tableExists(db,tableSchema,ALLOCATION,mysql);
        if(receiptExists!=allocationExists)throw new SQLException("Incomplete virtual settlement V17 schema");
        if(!receiptExists){
            try(var ddl=getClass().getResourceAsStream("/db/schema/wechat-virtual-settlement-v17.sql");
                var statement=db.createStatement()){
                for(String sql:new String(Objects.requireNonNull(ddl).readAllBytes(),StandardCharsets.UTF_8).split(";")){
                    if(!sql.isBlank())statement.execute(sql);
                }
            }
        }

        // Production can pre-create both tables with DBA credentials. Verification performs no DDL or DML.
        verifyTable(metadata,catalog,schema,RECEIPT,List.of("id"),RECEIPT_COLUMNS);
        verifyTable(metadata,catalog,schema,ALLOCATION,List.of("order_id","receipt_id"),ALLOCATION_COLUMNS);
        verifyReceiptKeys(metadata,catalog,schema);
        verifyAllocationForeignKeys(metadata,catalog,schema);
        verifyIndex(metadata,catalog,schema,RECEIPT,"ix_virtual_settlement_payer",
            List.of("app_id","offer_id","payer_scope","paid_at","id"));
        verifyIndex(metadata,catalog,schema,ALLOCATION,"ix_virtual_settlement_receipt",List.of("receipt_id"));
        verifyChecks(db,tableSchema,mysql);
    }

    private static boolean tableExists(Connection db,String schema,String table,boolean mysql)throws SQLException{
        String engine=mysql?",engine":"";
        try(var query=db.prepareStatement("SELECT table_type"+engine+" FROM information_schema.tables "
            +"WHERE table_schema=? AND LOWER(table_name)=?")){
            query.setString(1,schema);
            query.setString(2,table);
            try(var rows=query.executeQuery()){
                if(!rows.next())return false;
                if(!List.of("BASE TABLE","TABLE").contains(rows.getString(1))
                    ||(mysql&&!"InnoDB".equalsIgnoreCase(rows.getString(2)))){
                    throw new SQLException("Invalid V17 settlement table: "+table);
                }
                return true;
            }
        }
    }

    private static String identifier(DatabaseMetaData metadata,String name)throws SQLException{
        return metadata.storesUpperCaseIdentifiers()?name.toUpperCase(Locale.ROOT):name;
    }

    private static void verifyTable(DatabaseMetaData metadata,String catalog,String schema,String table,List<String> key,
                                    Map<String,Integer> expected)throws SQLException{
        String name=identifier(metadata,table);
        Map<String,Integer> columns=new HashMap<>(expected);
        try(var rows=metadata.getColumns(catalog,schema,name,null)){
            while(rows.next()){
                String column=rows.getString("COLUMN_NAME").toLowerCase(Locale.ROOT);
                Integer size=columns.remove(column);
                if(size==null||rows.getInt("NULLABLE")!=DatabaseMetaData.columnNoNulls
                    ||rows.getInt("DATA_TYPE")!=(size==0?Types.BIGINT:Types.VARCHAR)
                    ||(size>0&&rows.getInt("COLUMN_SIZE")!=size)
                    ||(size==0&&rows.getString("TYPE_NAME").toLowerCase(Locale.ROOT).contains("unsigned"))
                    ||("allocated".equals(column)&&!"0".equals(rows.getString("COLUMN_DEF")))){
                    throw new SQLException("Invalid V17 settlement column: "+table+"."+column);
                }
            }
        }
        if(!columns.isEmpty())throw new SQLException("Missing V17 settlement columns: "+table);
        Map<Short,String> primary=new TreeMap<>();
        try(var keys=metadata.getPrimaryKeys(catalog,schema,name)){
            while(keys.next())primary.put(keys.getShort("KEY_SEQ"),keys.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
        }
        if(!new ArrayList<>(primary.values()).equals(key))throw new SQLException("Invalid V17 settlement primary key: "+table);
    }

    private static void verifyReceiptKeys(DatabaseMetaData metadata,String catalog,String schema)throws SQLException{
        Map<String,List<String>> unique=new HashMap<>();
        try(var keys=metadata.getIndexInfo(catalog,schema,identifier(metadata,RECEIPT),true,false)){
            while(keys.next()){
                String column=keys.getString("COLUMN_NAME");
                if(column!=null)unique.computeIfAbsent(keys.getString("INDEX_NAME"),ignored->new ArrayList<>())
                    .add(column.toLowerCase(Locale.ROOT));
            }
        }
        if(!unique.containsValue(List.of("reference"))||!unique.containsValue(List.of("source_id"))){
            throw new SQLException("Missing unique V17 settlement source or reference");
        }
    }

    private static void verifyAllocationForeignKeys(DatabaseMetaData metadata,String catalog,String schema)throws SQLException{
        Map<String,String> keys=new HashMap<>();
        try(var rows=metadata.getImportedKeys(catalog,schema,identifier(metadata,ALLOCATION))){
            while(rows.next()){
                short deleteRule=rows.getShort("DELETE_RULE");
                if(deleteRule!=DatabaseMetaData.importedKeyNoAction&&deleteRule!=DatabaseMetaData.importedKeyRestrict){
                    throw new SQLException("Invalid V17 settlement foreign key deletion rule");
                }
                String source=rows.getString("FKCOLUMN_NAME").toLowerCase(Locale.ROOT);
                String target=(rows.getString("PKTABLE_NAME")+"."+rows.getString("PKCOLUMN_NAME")).toLowerCase(Locale.ROOT);
                if(keys.put(source,target)!=null)throw new SQLException("Duplicate V17 settlement allocation foreign key");
            }
        }
        if(!keys.equals(Map.of("order_id","club_order.id","receipt_id",RECEIPT+".id"))){
            throw new SQLException("Missing V17 settlement allocation foreign keys");
        }
    }

    private static void verifyIndex(DatabaseMetaData metadata,String catalog,String schema,String table,String expectedName,
                                    List<String> expectedColumns)throws SQLException{
        Map<Short,String> columns=new TreeMap<>();
        try(var rows=metadata.getIndexInfo(catalog,schema,identifier(metadata,table),false,false)){
            while(rows.next()){
                if(expectedName.equalsIgnoreCase(rows.getString("INDEX_NAME"))){
                    columns.put(rows.getShort("ORDINAL_POSITION"),rows.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
                }
            }
        }
        if(!new ArrayList<>(columns.values()).equals(expectedColumns)){
            throw new SQLException("Missing or incompatible V17 settlement index: "+expectedName);
        }
    }

    private static void verifyChecks(Connection db,String schema,boolean mysql)throws SQLException{
        String enforced=mysql?"t.enforced":"'YES'";
        Map<String,List<String>> checks=new HashMap<>();
        try(var query=db.prepareStatement("""
            SELECT LOWER(t.constraint_name), c.check_clause, """+enforced+"""

            FROM information_schema.table_constraints t
            JOIN information_schema.check_constraints c ON c.constraint_schema=t.constraint_schema
                AND c.constraint_name=t.constraint_name
            WHERE t.table_schema=? AND LOWER(t.table_name) IN (?,?) AND t.constraint_type='CHECK'
            """)){
            query.setString(1,schema);
            query.setString(2,RECEIPT);
            query.setString(3,ALLOCATION);
            try(var rows=query.executeQuery()){
                while(rows.next()){
                    if(!"YES".equalsIgnoreCase(rows.getString(3)))throw new SQLException("Unenforced V17 settlement constraint");
                    String normalized=rows.getString(2).toLowerCase(Locale.ROOT).replaceAll("[\\s`\"()]","")
                        .replace("cast0asbigint","0");
                    checks.put(rows.getString(1),java.util.Arrays.stream(normalized.split("and")).sorted().toList());
                }
            }
        }
        if(!checks.equals(CHECKS))throw new SQLException("Invalid V17 settlement amount or timestamp constraints");
    }
}
