package db.migration;

import com.example.valueinsoftbackend.Service.SubscriptionService;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Allows a separate checker to approve owner-submitted drafts in the synthetic Pilot branch. */
public class V225__uat_pilot_receipt_checker extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        if (!SubscriptionService.isUatEnvironment(System.getenv())) return;

        try (var statement = context.getConnection().createStatement()) {
            statement.executeUpdate("""
                INSERT INTO public.tenant_user_grant_overrides
                    (tenant_id, user_id, capability_key, scope_type, scope_branch_id, reason, source)
                SELECT 1, u.id, capability.key, 'branch', 1, 'Synthetic Pilot inventory checker', 'migration'
                FROM public.users u CROSS JOIN (VALUES
                    ('inventory.draft.approve'), ('inventory.pricing.cost.read')) capability(key)
                WHERE u.id=3 AND u."userName"='pilotclerk'
                ON CONFLICT DO NOTHING
                """);
        }
    }
}
