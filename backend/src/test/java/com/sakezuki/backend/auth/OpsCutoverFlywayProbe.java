package com.sakezuki.backend.auth;

import org.flywaydb.core.Flyway;

public final class OpsCutoverFlywayProbe {
    private OpsCutoverFlywayProbe() {}

    public static void main(String[] args) {
        String url = System.getenv("CUTOVER_JDBC_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/sakezuki_cutover_it\\?serverTimezone=UTC")) {
            throw new IllegalStateException("Expected the disposable loopback cutover schema");
        }
        String user = System.getenv("CUTOVER_DB_USER");
        var settings = Flyway.configure().dataSource(url, user, System.getenv("CUTOVER_DB_PASSWORD"));
        if (args[0].equals("bootstrap-v18")) settings.locations("filesystem:" + args[1]).target("18");
        if (args[0].equals("migrate")) settings.target("25");
        if (args[0].equals("upgrade-v26")) settings.target("26");

        if (args[0].equals("upgrade-v27")) settings.target("27");
        if (args[0].equals("upgrade-v28")) settings.target("28");
        var flyway = settings.load();
        switch (args[0]) {
            case "bootstrap-v18", "migrate", "upgrade-v26", "upgrade-v27", "upgrade-v28" -> {
                if (!"cutover_migrator".equals(user)) throw new IllegalArgumentException("Migrator required");
                int expected = switch (args[0]) {
                    case "bootstrap-v18" -> 18;
                    case "migrate" -> 7;
                    default -> 1;
                };
                if (flyway.migrate().migrationsExecuted != expected) {
                    throw new IllegalStateException("Unexpected migration count");
                }
            }
            case "validate" -> {
                if (!"cutover_runtime".equals(user)) throw new IllegalArgumentException("Runtime user required");
                flyway.validate();
                if (flyway.info().pending().length != 0 || !"28".equals(flyway.info().current().getVersion().getVersion())) {
                    throw new IllegalStateException("Expected a fully applied V28");
                }
            }
            default -> throw new IllegalArgumentException("Unknown cutover phase");
        }
    }
}
