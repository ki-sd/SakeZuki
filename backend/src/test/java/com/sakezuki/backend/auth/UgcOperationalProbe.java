package com.sakezuki.backend.auth;

import com.sakezuki.backend.image.ImagePublicationService;
import com.sakezuki.backend.recommend.dto.SakeRecommendCondition;
import com.sakezuki.backend.recommend.mapper.RecommendMapper;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import org.flywaydb.core.Flyway;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

public final class UgcOperationalProbe {
    private UgcOperationalProbe() {}

    static void requireUrl(String url) {
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:3314/sakezuki_ops_(live|restored|v5)\\?serverTimezone=UTC")) {
            throw new IllegalStateException("Expected the disposable UGC rehearsal schema on port 3314");
        }
    }

    public static void main(String[] args) throws Exception {
        String url = System.getenv("AUTH_TEST_JDBC_URL");
        requireUrl(url);
        String user = System.getenv("OPS_SQL_USER");
        String password = System.getenv("OPS_SQL_PASSWORD");
        switch (args[0]) {
            case "migrate", "validate" -> {
                if (!"catalog_it_migrator".equals(user)) throw new IllegalArgumentException("Migrator required");
                var flyway = Flyway.configure().dataSource(url, user, password).target(args[1]).load();
                if (args[0].equals("migrate")) System.out.println("MIGRATIONS " + flyway.migrate().migrationsExecuted);
                else {
                    flyway.validate();
                    System.out.println("VALIDATED " + args[1]);
                }
            }
            case "seed" -> {
                if (!"catalog_it_backend".equals(user) || !url.contains("_live?")) throw new IllegalArgumentException();
                try (var c = DriverManager.getConnection(url,user,password)) { seed(c); }
            }
            case "session" -> {
                if (!List.of("catalog_it_legacy","catalog_it_backend").contains(user)) throw new IllegalArgumentException();
                try (var c = DriverManager.getConnection(url,user,password);
                     var input = new java.io.BufferedReader(new java.io.InputStreamReader(System.in))) {
                    try (var q = c.createStatement(); var rows = q.executeQuery("SELECT CONNECTION_ID()")) {
                        rows.next();
                        System.out.println("SESSION " + rows.getLong(1));
                    }
                    for (String line; (line=input.readLine())!=null;) {
                        try (var q = c.createStatement()) {
                            if (line.equals("write")) {
                                q.executeUpdate("UPDATE SAKE SET name_ja=name_ja WHERE no=1");
                                System.out.println("WROTE");
                            } else if (line.equals("ping")) {
                                q.executeQuery("SELECT 1").close();
                                System.out.println("ALIVE");
                            } else throw new IllegalArgumentException("Unexpected command");
                        } catch (SQLException failure) {
                            System.out.println("DENIED " + failure.getErrorCode());
                        }
                    }
                } catch (SQLException failure) {
                    System.out.println("DENIED " + failure.getErrorCode());
                }
            }
            default -> throw new IllegalArgumentException("Unknown probe operation");
        }
    }

    private static void seed(Connection c) throws SQLException {
        var encoder = new BCryptPasswordEncoder();
        long now = java.time.Instant.now().getEpochSecond();
        for (String actor : List.of("LOGIN","SECOND","ADMIN","OTHER_ADMIN","LOAD0","LOAD1","LOAD2","LOAD3","LOAD4")) {
            String email = System.getenv("AUTH_TEST_"+actor+"_EMAIL");
            long no;
            try (var add = c.prepareStatement("INSERT INTO MEMBER(email,password,name,address1,phone) VALUES(?,?,?,? ,?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                add.setString(1,email);
                add.setString(2,encoder.encode(System.getenv("AUTH_TEST_"+actor+"_PASSWORD")));
                add.setString(3,"Operational rehearsal");
                add.setString(4,"Synthetic");
                add.setString(5,"ops-"+UUID.randomUUID().toString().substring(0,12));
                add.executeUpdate();
                try (var rows = add.getGeneratedKeys()) { rows.next(); no=rows.getLong(1); }
            }
            try (var add = c.prepareStatement("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,?)")) {
                add.setLong(1,no);
                add.setString(2,actor.contains("ADMIN") ? "ROLE_ADMIN" : "ROLE_USER");
                add.executeUpdate();
            }
            if (!actor.contains("ADMIN")) {
                try (var sql = c.createStatement()) {
                    sql.executeUpdate("INSERT INTO MEMBER_VERIFICATION VALUES("+no+",'ops','ops-"+no+"',"+now+","+now+",TRUE)");
                    sql.executeUpdate("INSERT INTO CREDIT_ACCOUNT VALUES("+no+",10)");
                    sql.executeUpdate("INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch)"
                            +" VALUES("+no+",'INITIAL','GRANT',10,10,"+now+")");
                }
            }
        }
        try (var sql = c.createStatement()) {
            sql.executeUpdate("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) SELECT 'ops cached food',no,'synthetic' FROM SAKE ORDER BY no LIMIT 3");
        }
    }

    static ImageStorage.Readable store(Path root, Predicate<ImageStorage.ObjectKey> fail) {
        return new ImageStorage.Readable() {
            @Override public boolean createIfAbsent(ObjectKey key, String mime, String sha256, byte[] bytes) throws IOException {
                if (fail.test(key)) throw new IOException("synthetic operational storage failure");
                Path destination = root.resolve(key.value());
                Files.createDirectories(destination.getParent());
                Path temporary = Files.createTempFile(destination.getParent(),"ops-",".tmp");
                try {
                    Files.write(temporary,bytes);
                    Files.createLink(destination,temporary);
                } catch (java.nio.file.FileAlreadyExistsException exists) {
                    return false;
                } finally {
                    Files.deleteIfExists(temporary);
                }
                // The fixture flag is scoped to this asset and can pause a test-owned JVM after durable PUT.
                Path pause = root.resolveSibling("pause-"+key.value().split("/")[1]);
                if (root.getFileName().toString().equals("delivery") && Files.exists(pause)) {
                    Files.createFile(root.resolveSibling(pause.getFileName()+".reached"));
                    long deadline = System.nanoTime() + java.time.Duration.ofSeconds(30).toNanos();
                    while (Files.exists(pause) && System.nanoTime()<deadline) {
                        try { Thread.sleep(25); }
                        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException(interrupted); }
                    }
                }
                return true;
            }

            @Override public Optional<ObjectInfo> read(ObjectKey key, int max) throws IOException {
                return readPayload(key,max).map(value -> new ObjectInfo(value.contentType(),value.cacheControl(),
                        value.declaredSha256(),ImageTransform.sha256(value.bytes()),value.bytes().length));
            }

            @Override public Optional<Payload> readPayload(ObjectKey key, int max) throws IOException {
                try (var input = Files.newInputStream(root.resolve(key.value()))) {
                    byte[] bytes = input.readNBytes(max+1);
                    if (bytes.length>max) throw new ReadLimitExceeded();
                    String name = Path.of(key.value()).getFileName().toString();
                    return Optional.of(new Payload(name.endsWith(".png") ? "image/png" : "image/jpeg",
                            CACHE_CONTROL,name.substring(0,64),bytes));
                } catch (java.nio.file.NoSuchFileException missing) {
                    return Optional.empty();
                }
            }
        };
    }

    @TestConfiguration(proxyBeanMethods=false)
    static class Fixtures {
        @Bean ProbeController opsController(RecommendMapper recommendations, ImagePublicationService images, DataSource datasource) {
            return new ProbeController(recommendations,images,datasource);
        }
    }

    @TestComponent
    @RestController
    static class ProbeController {
        private final RecommendMapper recommendations;
        private final ImagePublicationService images;
        private final DataSource datasource;

        ProbeController(RecommendMapper recommendations, ImagePublicationService images, DataSource datasource) {
            this.recommendations = recommendations;
            this.images = images;
            this.datasource = datasource;
        }

        @GetMapping("/api/admin/ops-metrics")
        Map<String,Long> metrics() throws SQLException {
            var pool = datasource.unwrap(com.zaxxer.hikari.HikariDataSource.class).getHikariPoolMXBean();
            var runtime = Runtime.getRuntime();
            return Map.of("active", (long) pool.getActiveConnections(), "waiting", (long) pool.getThreadsAwaitingConnection(),
                    "total", (long) pool.getTotalConnections(), "heap", runtime.totalMemory()-runtime.freeMemory());
        }

        @GetMapping("/api/admin/ops-candidates")
        List<Long> candidates(@RequestParam String type) {
            var condition = new SakeRecommendCondition();
            condition.setSakeTypes(List.of(type));
            return recommendations.getSakeRecommendCandidates(condition).stream().map(row -> row.getNo()).toList();
        }

        @PostMapping("/api/admin/ops-revoke-image")
        void revoke(@RequestParam UUID asset) {
            images.recordRights(asset, ImagePublicationService.Decision.REVOKED,"synthetic rehearsal","ops",null,null);
        }
    }
}
