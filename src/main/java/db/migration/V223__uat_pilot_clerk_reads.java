package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Browser bootstrap reads for the synthetic UAT maker. Never change role defaults. */
public class V223__uat_pilot_clerk_reads extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        if (!"4ce22a02-55c3-4485-810e-f39fc757d450".equals(System.getenv("RAILWAY_PROJECT_ID"))
                || !"892841a9-e92f-4d92-9650-491dce348e76".equals(System.getenv("RAILWAY_ENVIRONMENT_ID"))) return;
        try (var statement = context.getConnection().createStatement()) {
            statement.executeUpdate("""
                INSERT INTO public.tenant_user_grant_overrides
                    (tenant_id,user_id,capability_key,scope_type,scope_branch_id,reason,source)
                SELECT 1,u.id,c.key,c.scope,CASE WHEN c.scope='branch' THEN 1 END,'Synthetic Pilot browser bootstrap','migration'
                FROM public.users u CROSS JOIN (VALUES
                    ('profile.self.read','self'),('company.settings.read','branch'),
                    ('suppliers.account.read','branch')) c(key,scope)
                WHERE u.id=3 AND u."userName"='pilotclerk'
                ON CONFLICT DO NOTHING
                """);
        }
    }
}
