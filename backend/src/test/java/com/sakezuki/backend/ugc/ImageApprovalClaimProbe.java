package com.sakezuki.backend.ugc;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Claims through the same repository in a fresh JVM and MySQL connection. */
public final class ImageApprovalClaimProbe {
    public static void main(String[] args) {
        String url = System.getenv("AUTH_TEST_JDBC_URL");
        if (url == null || !url.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?")) {
            throw new IllegalStateException("An isolated auth test database is required");
        }
        var source = new DriverManagerDataSource(url, System.getenv("AUTH_TEST_DB_USER"),
                System.getenv("AUTH_TEST_DB_PASSWORD"));
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var repository = new ImageApprovalJobs(JdbcClient.create(source));
        var claimed = transaction.execute(status -> repository.claim()).orElseThrow();
        System.out.println("CLAIMED " + claimed.id());
    }
}
