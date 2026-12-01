package com.sakezuki.tools.images;

import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import com.sakezuki.imagecore.R2ImageStorage;
import com.sakezuki.imagecore.VerifiedImageStorage;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static java.nio.file.StandardOpenOption.APPEND;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

public final class R2RolePreflight {
    private static final String CONFIRM = "sakezuki-service-role-buckets";

    private enum Role {
        STAGING("staging", "IMAGE_STAGING_R2_"),
        DELIVERY("delivery", "IMAGE_DELIVERY_R2_"),
        PRIVATE_RW("private-delivery", "IMAGE_PRIVATE_DELIVERY_R2_"),
        PRIVATE_RO("private-delivery", "R2_READONLY_");

        final String bucket;
        final String prefix;

        Role(String suffix, String prefix) {
            this.bucket = "sakezuki-images-" + suffix;
            this.prefix = prefix;
        }
    }

    private record Target(Role role, R2ImageStorage storage, S3Client cleanup) implements AutoCloseable {
        @Override public void close() {
            try {
                storage.close();
            } finally {
                if (cleanup != null) cleanup.close();
            }
        }
    }

    private record Fixture(ImageStorage.ObjectKey key, ImageTransform.Output output) {
        ImageTransform.Info info() { return output.transformed(); }
    }

    private record ObjectEntry(Target owner, Fixture fixture) {}

    @FunctionalInterface
    private interface Check {
        void run() throws Exception;
    }

    private static final class Failure extends Exception {
        Failure(String reason) { super(reason); }
    }

    private final Traffic traffic = new Traffic();
    private final List<ObjectEntry> pendingCleanup = new ArrayList<>();
    private Path manifest;
    private long storedBytes;

    public static void main(String[] args) {
        var run = new R2RolePreflight();
        boolean passed = false;
        try {
            require(Runtime.version().feature() == 21, "java_21_required");
            if (Arrays.equals(args, new String[]{"--self-test"})) {
                run.selfTest();
            } else {
                require(args.length == 0 && CONFIRM.equals(System.getenv("R2_SMOKE_CONFIRM")), "confirmation_required");
                run.live();
            }
            passed = true;
        } catch (Exception ex) {
            String reason = ex instanceof Failure ? ex.getMessage() : ex.getClass().getSimpleName();
            System.err.printf("failed=%s result=%s%n", reason, result(ex));
        } finally {
            System.out.printf("GET=%d PUT=%d DELETE=%d HTTP412=%d acknowledged_stored_bytes=%d cleanup_pending=%d%n",
                    run.traffic.get, run.traffic.put, run.traffic.delete, run.traffic.precondition,
                    run.storedBytes, run.pendingCleanup.size());
        }
        if (!passed) System.exit(1);
    }

    private void live() throws Exception {
        Set<String> keys = new HashSet<>();
        for (Role role : Role.values()) {
            require(keys.add(env(role.prefix + "ACCESS_KEY_ID")), "roles_require_distinct_access_keys");
            env(role.prefix + "SECRET_ACCESS_KEY");
            if (role != Role.PRIVATE_RO) {
                require(role.bucket.equals(env(role.prefix + "BUCKET")), "unexpected_bucket_" + role);
                require(endpoint(role).equals(endpoint(Role.STAGING)), "accounts_must_match");
                require("auto".equals(System.getenv().getOrDefault(role.prefix + "REGION", "auto")), "region_must_be_auto");
            }
        }
        var fixtures = List.of(fixture("jpeg"), fixture("png"));
        manifest = Path.of("build", "r2-role-preflight", UUID.randomUUID() + ".tsv");
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, "state\tbucket\tkey\tbytes\tsha256\n", CREATE_NEW);
        System.out.println("manifest=" + manifest);

        try (Target staging = connect(Role.STAGING); Target delivery = connect(Role.DELIVERY);
             Target privateRw = connect(Role.PRIVATE_RW); Target privateRo = connect(Role.PRIVATE_RO)) {
            var owners = List.of(staging, delivery, privateRw);
            try {
                for (Fixture item : fixtures) {
                    create(staging, staging, item, item.output().bytes(), false);
                    byte[] bytes = verify(staging, item);
                    int precondition = traffic.precondition;
                    require(!put(staging, item, bytes) && traffic.precondition == precondition + 1, "duplicate_requires_412");
                    for (Target destination : List.of(delivery, privateRw)) {
                        create(destination, destination, item, bytes, false);
                        verify(destination, item);
                        System.out.printf("verified_copy=%s->%s mime=%s dimensions=%dx%d bytes=%d sha256=%s%n",
                                staging.role(), destination.role(), item.info().mimeType(), item.info().width(),
                                item.info().height(), bytes.length, item.info().sha256());
                    }
                    verify(privateRo, item);
                    System.out.printf("verified_get=%s mime=%s%n", privateRo.role(), item.info().mimeType());
                    negativeIntegrity(staging.storage(), item, bytes);
                }

                for (Target actor : List.of(staging, delivery, privateRw, privateRo)) {
                    for (Target owner : owners) {
                        if (actor == owner || actor.role() == Role.PRIVATE_RO && owner == privateRw) continue;
                        // 이미 검증된 키에 GET을 보내 404를 권한 거부로 오인하지 않는다.
                        denied(actor, owner, "GET", () -> verifyAs(actor, owner, fixtures.getFirst()));
                        Fixture probe = fixture("png");
                        denied(actor, owner, "PUT", () -> create(actor, owner, probe, probe.output().bytes(), true));
                    }
                }
                Fixture probe = fixture("png");
                denied(privateRo, privateRw, "PUT", () -> create(privateRo, privateRw, probe, probe.output().bytes(), true));
            } finally {
                cleanup();
            }
        }
        require(pendingCleanup.isEmpty(), "cleanup_incomplete");
        System.out.println("role_preflight=PASS");
    }

    private Target connect(Role role) throws Failure {
        String endpoint = endpoint(role);
        String access = env(role.prefix + "ACCESS_KEY_ID");
        String secret = env(role.prefix + "SECRET_ACCESS_KEY");
        var storage = R2ImageStorage.connect(endpoint, role.bucket, "auto", access, secret, traffic);
        if (role == Role.PRIVATE_RO) return new Target(role, storage, null);
        try {
            // 삭제 기능은 검증에서 생성한 키를 정리하는 이 도구에만 둔다.
            S3Client cleanup = S3Client.builder().endpointOverride(URI.create(endpoint)).region(Region.of("auto"))
                    .forcePathStyle(true)
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(access, secret)))
                    .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(3))
                            .socketTimeout(Duration.ofSeconds(10)))
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(20)).addExecutionInterceptor(traffic))
                    .build();
            return new Target(role, storage, cleanup);
        } catch (RuntimeException ex) {
            storage.close();
            throw ex;
        }
    }

    private void create(Target actor, Target owner, Fixture item, byte[] bytes, boolean permissionProbe) throws Exception {
        var entry = new ObjectEntry(owner, item);
        record(entry, "PUT_ATTEMPTED");
        boolean created;
        try {
            if (actor.role().bucket.equals(owner.role().bucket)) {
                created = put(actor, item, bytes);
            } else {
                try (var probe = crossStorage(actor, owner)) {
                    created = put(probe, item, bytes);
                }
            }
        } catch (IOException ex) {
            record(entry, accessDenied(ex) ? "DENIED" : "PUT_UNCONFIRMED");
            throw ex;
        }
        if (!created) {
            record(entry, "KEY_ALREADY_EXISTS");
            throw new Failure("test_key_already_exists");
        }
        // 응답이 확인된 이 실행의 키만 정리한다. 응답 유실은 매니페스트에서 별도 확인한다.
        pendingCleanup.add(entry);
        storedBytes += bytes.length;
        record(entry, "CREATED");
        require(!permissionProbe, "unexpected_put_allowed_" + actor.role() + "_to_" + owner.role());
    }

    private void denied(Target actor, Target owner, String method, Check check) throws Exception {
        try {
            check.run();
        } catch (IOException ex) {
            if (!accessDenied(ex)) throw ex;
            System.out.printf("403 AccessDenied %s %s -> %s%n", method, actor.role(), owner.role());
            return;
        }
        throw new Failure("unexpected_access_" + method + "_" + actor.role() + "_to_" + owner.role());
    }

    private void verifyAs(Target actor, Target owner, Fixture item) throws Exception {
        try (var probe = crossStorage(actor, owner)) {
            VerifiedImageStorage.readForCopy(probe, item.key(), item.info());
        }
    }

    private R2ImageStorage crossStorage(Target actor, Target owner) throws Failure {
        var role = actor.role();
        return R2ImageStorage.connect(endpoint(role), owner.role().bucket, "auto",
                env(role.prefix + "ACCESS_KEY_ID"), env(role.prefix + "SECRET_ACCESS_KEY"), traffic);
    }

    private static byte[] verify(Target target, Fixture item) throws Exception {
        byte[] bytes = VerifiedImageStorage.readVerified(target.storage(), item.key(), item.info());
        var decoded = ImageIO.read(new ByteArrayInputStream(bytes));
        require(decoded != null && decoded.getWidth() == item.info().width()
                && decoded.getHeight() == item.info().height(), "read_raster_mismatch");
        require(Arrays.equals(bytes, item.output().bytes()), "read_bytes_mismatch");
        return bytes;
    }

    private void cleanup() {
        var iterator = pendingCleanup.iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var owner = entry.owner();
            var item = entry.fixture();
            try {
                verify(owner, item);
                owner.cleanup().deleteObject(r -> r.bucket(owner.role().bucket).key(item.key().value()));
                require(owner.storage().read(item.key(), item.info().byteLength()).isEmpty(), "delete_not_verified");
                record(entry, "DELETED_VERIFIED");
                iterator.remove();
            } catch (Exception ex) {
                System.err.printf("cleanup_pending=%s/%s result=%s%n", owner.role().bucket, item.key().value(), result(ex));
            }
        }
    }

    private void record(ObjectEntry entry, String state) throws IOException {
        var item = entry.fixture();
        Files.writeString(manifest, "%s\t%s\t%s\t%d\t%s%n".formatted(state, entry.owner().role().bucket,
                item.key().value(), item.info().byteLength(), item.info().sha256()), APPEND);
    }

    private void selfTest() throws Exception {
        for (String format : List.of("jpeg", "png")) {
            var item = fixture(format);
            // 로컬 검증은 실제 인증정보 없이 수행하며 잘못된 바이트의 PUT 전 차단을 확인한다.
            try (var local = R2ImageStorage.connect("https://00000000000000000000000000000000.r2.cloudflarestorage.com",
                    Role.STAGING.bucket, "auto", "offline", "offline", traffic)) {
                negativeIntegrity(local, item, item.output().bytes());
            }
        }
        require(traffic.get + traffic.put + traffic.delete == 0, "self_test_sent_network_requests");
        System.out.println("offline_self_test=PASS");
    }

    private void negativeIntegrity(R2ImageStorage storage, Fixture item, byte[] bytes) throws Exception {
        int initialPuts = traffic.put;
        byte[] corrupt = bytes.clone();
        corrupt[0] ^= 1;
        try {
            put(storage, item, corrupt);
            throw new Failure("corrupted_payload_accepted");
        } catch (IOException ex) {
            require("invalid object payload".equals(ex.getMessage()) && initialPuts == traffic.put,
                    "corrupted_payload_not_rejected_locally");
        }
        // 정상 이미지에 잘못된 메타데이터를 주입해 검증한다. R2에는 손상 객체를 저장하지 않는다.
        var invalid = new ImageStorage.Readable() {
            @Override public Optional<ImageStorage.Payload> readPayload(ImageStorage.ObjectKey key, int max) {
                return Optional.of(new ImageStorage.Payload(item.info().mimeType(), ImageStorage.CACHE_CONTROL,
                        "0".repeat(64), bytes));
            }
            @Override public Optional<ImageStorage.ObjectInfo> read(ImageStorage.ObjectKey key, int max) {
                throw new UnsupportedOperationException();
            }
            @Override public boolean createIfAbsent(ImageStorage.ObjectKey key, String type, String hash, byte[] body) {
                throw new UnsupportedOperationException();
            }
        };
        try {
            VerifiedImageStorage.readVerified(invalid, item.key(), item.info());
            throw new Failure("incorrect_metadata_accepted");
        } catch (ImageStorage.IntegrityMismatch expected) {
            System.out.println("local_integrity_checks=PASS");
        }
    }

    private static boolean put(Target target, Fixture item, byte[] bytes) throws IOException {
        return put(target.storage(), item, bytes);
    }

    private static boolean put(R2ImageStorage storage, Fixture item, byte[] bytes) throws IOException {
        return storage.createIfAbsent(item.key(), item.info().mimeType(), item.info().sha256(), bytes);
    }

    private static Fixture fixture(String format) throws Exception {
        boolean alpha = format.equals("png");
        var image = new BufferedImage(48, 32, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, ((alpha ? 128 : 255) << 24) | (x * 5 << 16) | (y * 7 << 8) | 64);
            }
        }
        var buffer = new ByteArrayOutputStream();
        require(ImageIO.write(image, format, buffer), "fixture_writer_missing");
        String mime = alpha ? ImageTransform.PNG : ImageTransform.JPEG;
        var output = ImageTransform.convert(mime, buffer.toByteArray(), Set.of());
        require(mime.equals(output.transformed().mimeType()) && output.transformed().width() == 48
                && output.transformed().height() == 32, "fixture_transform_mismatch");
        return new Fixture(ImageStorage.ObjectKey.forAsset(UUID.randomUUID(), output.version(), output.transformed()), output);
    }

    private static String endpoint(Role role) throws Failure {
        return env((role == Role.PRIVATE_RO ? Role.PRIVATE_RW : role).prefix + "ENDPOINT");
    }

    private static String env(String name) throws Failure {
        String value = System.getenv(name);
        require(value != null && !value.isBlank(), "missing_" + name);
        return value;
    }

    private static void require(boolean condition, String reason) throws Failure {
        if (!condition) throw new Failure(reason);
    }

    private static boolean accessDenied(Throwable error) {
        return result(error).equals("403 AccessDenied");
    }

    private static String result(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof S3Exception s3) {
                String code = s3.awsErrorDetails() == null ? "" : s3.awsErrorDetails().errorCode();
                if (code == null || !Set.of("AccessDenied", "InvalidAccessKeyId", "SignatureDoesNotMatch",
                        "InvalidToken", "NoSuchKey", "NoSuchBucket", "PreconditionFailed").contains(code)) {
                    code = "other_s3_error";
                }
                return s3.statusCode() + " " + code;
            }
        }
        return error instanceof ImageStorage.ObjectMissing ? "object_missing" : "local_or_transport_error";
    }

    private static final class Traffic implements ExecutionInterceptor {
        int get;
        int put;
        int delete;
        int precondition;

        @Override public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
            switch (context.httpRequest().method()) {
                case GET -> get++;
                case PUT -> put++;
                case DELETE -> delete++;
                default -> throw new IllegalStateException("unexpected preflight HTTP method");
            }
        }

        @Override public void afterTransmission(Context.AfterTransmission context, ExecutionAttributes attributes) {
            if (context.httpResponse().statusCode() == 412) precondition++;
        }
    }
}
