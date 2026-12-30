package com.aliyun.sdk.service.oss2.encryption;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/** Safe publication of GCM downloads that require explicit authentication. */
public final class GcmDownloads {
    private GcmDownloads() {}

    /**
     * Copies an unread download from the beginning, verifies it, closes it, and atomically publishes it to {@code target}.
     * Rejects streams that cannot prove they are unread. Does not fall back to a non-atomic move.
     */
    public static void ensureWrite(VerifiableInputStream source, Path target) throws IOException {
        Objects.requireNonNull(source, "source");
        Path temp = null;
        try {
            try (VerifiableInputStream input = source) {
                if (!input.isAtStart()) {
                    throw new IOException("GCM file publication requires an unread download stream");
                }
                Path destination = Objects.requireNonNull(target, "target").toAbsolutePath();
                temp = Files.createTempFile(destination.getParent(), ".oss-gcm-", ".part");
                try (OutputStream output = Files.newOutputStream(temp)) {
                    byte[] bytes = new byte[8192];
                    int read;
                    while ((read = input.read(bytes)) != -1) {
                        output.write(bytes, 0, read);
                    }
                    input.verify();
                }
            }
            Files.move(temp, target.toAbsolutePath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException | Error failure) {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException | RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }
}