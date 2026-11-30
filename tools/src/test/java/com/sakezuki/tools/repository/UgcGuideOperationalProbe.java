package com.sakezuki.tools.repository;

import com.sakezuki.tools.model.BrandData;
import com.sakezuki.tools.model.BreweryData;
import com.sakezuki.tools.model.SakeData;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;

public final class UgcGuideOperationalProbe {
    private UgcGuideOperationalProbe() {}

    public static void main(String[] args) throws Exception {
        String url = System.getenv("AUTH_TEST_JDBC_URL");
        if (!"jdbc:mysql://127.0.0.1:3314/sakezuki_ops_live?serverTimezone=UTC".equals(url)) {
            throw new IllegalStateException("Disposable UGC rehearsal database required");
        }
        CatalogTransaction.Connections connect = () -> DriverManager.getConnection(url, "catalog_it_guide",
                System.getenv("OPS_GUIDE_PASSWORD"));
        try (var db = connect.open()) { GuideWritePreflight.verify(db); }
        System.out.println("GUIDE_READY");
        try (var lines = new BufferedReader(new InputStreamReader(System.in))) {
            for (String line; (line=lines.readLine())!=null;) {
                var fields = line.split("\t", -1);
                long key = Long.parseLong(fields[0]);
                String name = fields[1];
                long[] time = new long[3];
                int[] retries = new int[1];
                try {
                    CatalogTransaction.run(connect, db -> save(db,key,name,time), attempt -> {
                        retries[0]++;
                        Thread.sleep(ThreadLocalRandom.current().nextLong(25,75));
                    });
                    report("OK",time,retries[0]);
                } catch (GuideReviewRequired review) {
                    report(review.finding().reason(),time,retries[0]);
                } catch (SQLException failure) {
                    report("SQL_"+failure.getErrorCode(),time,retries[0]);
                }
            }
        }
    }

    private static void save(Connection db, long key, String name, long[] time) throws SQLException {
        long start = System.nanoTime();
        try (var q = db.createStatement(); var lock = q.executeQuery("SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE")) {
            if (!lock.next()) throw new SQLException("V9 missing");
        }
        time[0] = System.nanoTime()-start;
        time[1] = System.nanoTime();
        long brewery = new BreweryRepository(db).save(BreweryData.builder().sourceId("OpsBrewery").nameJa("Ops Guide Brewery").build());
        long brand = new BrandRepository(db).save(BrandData.builder().sourceId("OpsBrand"+key).nameJa("Ops Brand "+key).build(),brewery);
        new SakeRepository(db).save(SakeData.builder().sourceId(key).nameJa(name).build(),brewery,brand);
    }

    private static void report(String result, long[] time, int retries) {
        time[2] = time[1]==0 ? 0 : System.nanoTime()-time[1];
        System.out.printf("RESULT %s %d %d %d%n", result,time[0],time[2],retries);
    }
}
