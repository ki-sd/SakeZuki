package com.sakezuki.tools.migration;

import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import com.sakezuki.tools.images.ImagePipeline;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static com.sakezuki.tools.migration.CatalogImageJobs.Mode.DEVELOPMENT;

/** Child JVM for the isolated MySQL suite. Storage and source media are local fixtures. */
public final class CatalogImageProcessFixture {
    public static void main(String[] args) throws Exception {
        UUID id = UUID.fromString(args[0]);
        var root = Path.of(args[1]);
        int limit = Integer.parseInt(args[2]);
        int stopAfterWrite = Integer.parseInt(args[3]);
        Path checkpoint = root.resolve("interrupted-object");
        var downloaded = new AtomicInteger();
        var bytes = Files.readAllBytes(Path.of("../backend/image-core/src/test/resources/webp/label-vp8.webp"));
        var media = ImageTransform.convertExternal("image/webp", bytes, Set.of());
        var source = CatalogImageWorkerMySqlTest.db("migrator");
        // Match the production CLI's isolated loopback test connection policy.
        source.setSslMode("DISABLED");
        source.setForceConnectionTimeZoneToSession(true);
        var worker = new CatalogImageWorker(new CatalogImageJobs(source),
                new FileStorage(root.resolve("stage")), new FileStorage(root.resolve("delivery")) {
                    @Override void written(ObjectKey key) throws IOException {
                        if (++writes != stopAfterWrite) return;
                        var marker = Files.writeString(checkpoint.resolveSibling("interrupted-object.tmp"), key.value());
                        Files.move(marker, checkpoint, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                        try {
                            new CountDownLatch(1).await();
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IOException(interrupted);
                        }
                    }
                }, (job, allowed) -> {
                    if (!allowed.getAsBoolean()) throw new IllegalStateException("inactive fixture lease");
                    downloaded.incrementAndGet();
                    var url = job.target().urls().preferred();
                    return new ImagePipeline.PersonalPreparation(new ImagePipeline.Prepared(url, url, media), null, null, null);
                });
        int processed = 0;
        long started = System.nanoTime();
        while (processed < limit) {
            int count = worker.execute(id, DEVELOPMENT, Math.min(100, limit - processed));
            if (count == 0) throw new IllegalStateException("fixture stopped before reaching its target");
            processed += count;
            System.out.printf("batch_processed=%d total=%d%n", count, processed);
        }
        System.out.printf("processed=%d downloaded=%d elapsed_ms=%d%n", processed, downloaded.get(),
                Duration.ofNanos(System.nanoTime() - started).toMillis());
    }

    static class FileStorage implements ImageStorage.Readable {
        final Path root;
        int writes;

        FileStorage(Path root) {
            this.root = root;
        }

        @Override public boolean createIfAbsent(ObjectKey key, String mime, String sha, byte[] bytes) throws IOException {
            Path object = root.resolve(key.value());
            Files.createDirectories(object.getParent());
            try (var output = new DataOutputStream(Files.newOutputStream(object, java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE))) {
                output.writeUTF(mime);
                output.writeUTF(sha);
                output.write(bytes);
            } catch (FileAlreadyExistsException existing) {
                return false;
            }
            written(key);
            return true;
        }

        void written(ObjectKey key) throws IOException {}

        @Override public Optional<Payload> readPayload(ObjectKey key, int max) throws IOException {
            try (var input = new DataInputStream(Files.newInputStream(root.resolve(key.value())))) {
                String mime = input.readUTF();
                String sha = input.readUTF();
                var bytes = input.readNBytes(max + 1);
                if (bytes.length > max) throw new ReadLimitExceeded();
                return Optional.of(new Payload(mime, CACHE_CONTROL, sha, bytes));
            } catch (java.nio.file.NoSuchFileException missing) {
                return Optional.empty();
            }
        }

        @Override public Optional<ObjectInfo> read(ObjectKey key, int max) throws IOException {
            return readPayload(key, max).map(p -> new ObjectInfo(p.contentType(), p.cacheControl(), p.declaredSha256(),
                    ImageTransform.sha256(p.bytes()), p.bytes().length));
        }
    }
}
