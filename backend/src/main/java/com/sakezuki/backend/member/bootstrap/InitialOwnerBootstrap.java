package com.sakezuki.backend.member.bootstrap;

import com.sakezuki.backend.config.SecurityConfig;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;

import javax.sql.DataSource;
import java.io.Console;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/** Operator-only entry point launched from the deployed backend container's interactive console. */
public final class InitialOwnerBootstrap {
    private InitialOwnerBootstrap() {}

    public static void main(String[] args) {
        try {
            run(args, System.getenv(), System.console());
        } catch (Rejected rejected) {
            System.err.println(rejected.getMessage());
            System.exit(1);
        } catch (SQLException | RuntimeException failed) {
            // Driver errors may include identity data or connection settings.
            System.err.println("초기 계정 생성의 DB 처리를 확인하세요. 결과가 불확실하면 재시도 전에 회원을 조회하세요.");
            System.exit(1);
        }
    }

    private static void run(String[] args, Map<String, String> env, Console console) throws SQLException {
        if (console == null) throw new Rejected("운영 Backend의 대화형 터미널이 필요합니다.");
        String schema = productionSchema(args, env);
        var dataSource = new DriverManagerDataSource(
                "jdbc:mysql://mysql:3306/" + schema + "?sslMode=REQUIRED&connectTimeout=5000&socketTimeout=15000",
                env.get("MYSQL_USER"), env.get("MYSQL_PASSWORD"));
        if (!("CREATE-INITIAL-OWNER " + schema).equals(console.readLine(
                "운영 mysql:3306/%s의 첫 회원을 생성합니다. 승인 문구 CREATE-INITIAL-OWNER %s: ", schema, schema)))
            throw new Rejected("운영 실행 승인 문구가 일치하지 않습니다.");

        String email = console.readLine("이메일: ");
        String name = console.readLine("이름: ");
        char[] password = console.readPassword("비밀번호 (16–72 UTF-8 바이트): ");
        char[] confirmation = null;
        try {
            confirmation = console.readPassword("비밀번호 확인: ");
            if (password == null || confirmation == null || !Arrays.equals(password, confirmation))
                throw new Rejected("비밀번호 확인이 일치하지 않습니다.");
            long owner = create(dataSource, schema, email, name, password, SecurityConfig.newPasswordEncoder());
            console.printf("VERIFIED_OWNER_NO=%d%n", owner);
        } finally {
            if (password != null) Arrays.fill(password, '\0');
            if (confirmation != null) Arrays.fill(confirmation, '\0');
        }
    }

    static String productionSchema(String[] args, Map<String, String> env) {
        if (args.length != 2 || !"--production".equals(args[0])
                || !args[1].matches("[a-zA-Z0-9_]{1,64}")
                || args[1].toLowerCase(Locale.ROOT).endsWith("_it")
                || !args[1].equals(env.get("MYSQL_DATABASE"))
                || !"mysql".equals(env.get("MYSQL_HOST")) || !"3306".equals(env.get("MYSQL_PORT"))
                || blank(env.get("MYSQL_USER")) || blank(env.get("MYSQL_PASSWORD")))
            throw new Rejected("운영 Backend의 Compose DB 설정과 --production 스키마를 확인하세요.");
        if (Stream.of("IDENTITY_TERMS_VERSION", "IDENTITY_PRIVACY_VERSION", "IDENTITY_TERMS_URL", "IDENTITY_PRIVACY_URL")
                .map(env::get).noneMatch(InitialOwnerBootstrap::blank))
            throw new Rejected("공개 가입을 사용 중인 환경에서는 초기 계정을 생성할 수 없습니다.");
        return args[1];
    }

    static long create(DataSource source, String schema, String email, String name, char[] password,
                       PasswordEncoder encoder) throws SQLException {
        email = email == null ? "" : email.strip();
        name = name == null ? "" : name.strip();
        if (email.length() > 255 || !email.matches("[^@\\s\\p{Cc}]+@[^@\\s\\p{Cc}]+\\.[^@\\s\\p{Cc}]+"))
            throw new Rejected("이메일 형식을 확인하세요.");
        if (name.isBlank() || name.length() > 50 || name.codePoints().anyMatch(Character::isISOControl))
            throw new Rejected("이름은 1–50자로 입력하세요.");

        String hash = encode(password, encoder);
        // This connection is dedicated to this attempt. Closing it also releases the server advisory lock.
        try (var db = source.getConnection()) {
            requireSchema(db, schema);
            try (var statement = db.createStatement(); var row = statement.executeQuery(
                    "SELECT GET_LOCK(CONCAT('initial-owner:',LEFT(SHA2(LOWER(DATABASE()),256),48)),0)")) {
                if (!row.next() || row.getInt(1) != 1)
                    throw new Rejected("다른 초기 계정 생성 작업이 진행 중입니다.");
            }
            db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            db.setAutoCommit(false);
            try {
                // A locking read sees the current rows and locks the empty primary-key range against inserts.
                try (var statement = db.createStatement(); var row = statement.executeQuery(
                        "SELECT no FROM MEMBER FORCE INDEX (PRIMARY) ORDER BY no LIMIT 1 FOR UPDATE")) {
                    if (row.next()) throw new Rejected("이미 회원이 있어 초기 계정을 생성할 수 없습니다.");
                }
                long member;
                try (var insert = db.prepareStatement(
                        "INSERT INTO MEMBER(email,name,password) VALUES(?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                    insert.setString(1, email);
                    insert.setString(2, name);
                    insert.setString(3, hash);
                    insert.executeUpdate();
                    try (var keys = insert.getGeneratedKeys()) {
                        if (!keys.next()) throw new SQLException("Missing member key");
                        member = keys.getLong(1);
                    }
                }
                insertDefault(db, "INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,'ROLE_USER')", member);
                insertDefault(db, "INSERT INTO MEMBER_GRADE(member_no,grade) VALUES(?,'일반회원')", member);
                db.commit();
                return member;
            } catch (SQLException | RuntimeException failure) {
                try {
                    db.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        }
    }

    private static String encode(char[] password, PasswordEncoder encoder) {
        if (password == null || CharBuffer.wrap(password).chars().anyMatch(Character::isISOControl)
                || CharBuffer.wrap(password).chars().allMatch(Character::isWhitespace))
            throw new Rejected("비밀번호를 확인하세요.");
        var bytes = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        int length = bytes.remaining();
        Arrays.fill(bytes.array(), (byte) 0);
        if (length < 16 || length > 72)
            throw new Rejected("비밀번호는 UTF-8 기준 16–72바이트여야 합니다.");
        return encoder.encode(CharBuffer.wrap(password));
    }

    private static void requireSchema(Connection db, String schema) throws SQLException {
        try (var statement = db.createStatement(); var row = statement.executeQuery("""
                SELECT DATABASE(),
                       EXISTS(SELECT 1 FROM flyway_schema_history WHERE version='17' AND success=1),
                       NOT EXISTS(SELECT 1 FROM flyway_schema_history WHERE success=0)
                """)) {
            if (!row.next() || !schema.equals(row.getString(1)) || !row.getBoolean(2) || !row.getBoolean(3))
                throw new Rejected("승인한 스키마에 성공한 Flyway V17 이력이 필요합니다.");
        }
    }

    private static void insertDefault(Connection db, String sql, long member) throws SQLException {
        try (var statement = db.prepareStatement(sql)) {
            statement.setLong(1, member);
            statement.executeUpdate();
        }
    }

    private static final class Rejected extends IllegalStateException {
        private Rejected(String message) { super(message); }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
