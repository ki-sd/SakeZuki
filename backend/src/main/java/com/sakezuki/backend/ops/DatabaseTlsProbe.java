package com.sakezuki.backend.ops;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** JDBC-only entry point for an approved slot's read-only preflight. */
public final class DatabaseTlsProbe {
    private DatabaseTlsProbe() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !args[0].matches("[0-9a-f-]{36}")) {
            throw new IllegalArgumentException("Expected database server UUID");
        }
        var properties = new Properties();
        properties.setProperty("user", System.getenv("MYSQL_USER"));
        properties.setProperty("password", System.getenv("MYSQL_PASSWORD"));
        properties.setProperty("connectTimeout", "5000");
        properties.setProperty("socketTimeout", "5000");
        Class.forName("com.mysql.cj.jdbc.Driver");
        // Spring/Flyway를 시작하지 않고 후보 이미지의 JDBC로 세션의 TLS와 DB 신원만 확인한다.
        try (var connection = DriverManager.getConnection(System.getenv("SPRING_DATASOURCE_URL"), properties);
             var query = connection.createStatement()) {
            connection.setReadOnly(true);
            try (var identity = query.executeQuery("SELECT @@server_uuid")) {
                if (!identity.next() || !args[0].equals(identity.getString(1))) {
                    throw new SQLException("Unexpected database server");
                }
            }
            try (var cipher = query.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")) {
                if (!cipher.next() || cipher.getString(2).isBlank()) {
                    throw new SQLException("Database session is not encrypted");
                }
            }
        }
        System.out.println("Database TLS verified");
    }
}
