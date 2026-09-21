package com.example.valueinsoftbackend.ai.sql;

import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import javax.sql.DataSource;

class AiSqlReportExecutionTest extends AiSqlReportContract {
    static final DataSource SOURCE = initialize();
    static DataSource initialize() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:f05;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(source).locations("classpath:db/f05-fixture").load().migrate();
        return source;
    }
    @Override DataSource dataSource() { return SOURCE; }
}
