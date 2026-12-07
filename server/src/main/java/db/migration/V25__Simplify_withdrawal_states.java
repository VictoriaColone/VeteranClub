package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Collapses withdrawal_request statuses into the 3-state workflow:
 * pending (待付款), paid (已付款), and rejected (已拒绝).
 * Rows previously in approved/processing still hold frozen wallet_income allocations,
 * while failed/cancelled rows already released their frozen allocations on transition.
 */
public class V25__Simplify_withdrawal_states extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 1; }

    @Override
    public void migrate(Context context) throws Exception {
        try (var statement = context.getConnection().createStatement()) {
            statement.executeUpdate("UPDATE withdrawal_request SET status = 'pending' WHERE status IN ('approved', 'processing')");
            statement.executeUpdate("UPDATE withdrawal_request SET status = 'rejected' WHERE status IN ('failed', 'cancelled')");
        }
    }
}
