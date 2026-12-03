package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.config.MysqlNamedLock;
import com.sakezuki.backend.credit.CreditProperties;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
class SharedGenerationBudgetMySqlTests {
    @Test
    void twoInstancesShareLockBudgetAndFailureAccounting() throws Exception {
        var url = System.getenv("AUTH_TEST_JDBC_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://(localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(\\?.*)?"));
        var source = new DriverManagerDataSource(url, System.getenv("AUTH_TEST_DB_USER"),
                System.getenv("AUTH_TEST_DB_PASSWORD"));
        var db = new JdbcTemplate(source);
        db.execute("CREATE TABLE SAKEZUKI_GENERATION_BUDGET (utc_day DATE PRIMARY KEY, attempts INT NOT NULL)");
        var props = new CreditProperties();
        props.setDailyGenerationLimit(2);
        var blue = new SharedGenerationBudget(source, props);
        var green = new SharedGenerationBudget(source, props);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var providerCalls = new AtomicInteger();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending = executor.submit(() -> blue.generate(() -> null, () -> {
                providerCalls.incrementAndGet();
                started.countDown();
                try {
                    assertTrue(finish.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
                return "generated";
            }));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertEquals(429, assertThrows(ResponseStatusException.class,
                        () -> green.generate(() -> null, providerCalls::incrementAndGet)).getStatusCode().value());
            } finally {
                finish.countDown();
            }
            assertEquals("generated", pending.get(5, TimeUnit.SECONDS));
        }
        assertEquals("cached", green.generate(() -> "cached", () -> fail("Cache hit called provider")));
        assertThrows(IllegalStateException.class, () -> green.generate(() -> null, () -> {
            providerCalls.incrementAndGet();
            throw new IllegalStateException("simulated provider error");
        }));
        assertEquals(429, assertThrows(ResponseStatusException.class,
                () -> blue.generate(() -> null, providerCalls::incrementAndGet)).getStatusCode().value());
        assertEquals(2, providerCalls.get());
        assertEquals(2, db.queryForObject("SELECT attempts FROM SAKEZUKI_GENERATION_BUDGET", Integer.class));
        var lock = new MysqlNamedLock(source, "sakezuki-generation", 0);
        try {
            int connection;
            assertTrue(lock.acquired());
            try (var statement = lock.connection().createStatement();
                 var row = statement.executeQuery("SELECT CONNECTION_ID()")) {
                assertTrue(row.next());
                connection = row.getInt(1);
            }
            db.execute("KILL CONNECTION " + connection);
        } finally {
            assertThrows(java.sql.SQLException.class, lock::close);
        }
        try (var successor = new MysqlNamedLock(source, "sakezuki-generation", 1)) {
            assertTrue(successor.acquired());
        }
    }
}
