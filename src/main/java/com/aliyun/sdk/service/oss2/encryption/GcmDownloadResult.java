package com.aliyun.sdk.service.oss2.encryption;

import java.io.IOException;

/** A completed transfer to a sink. The sink contents remain untrusted until {@link #verify()} succeeds. */
public final class GcmDownloadResult implements AutoCloseable {
    private final long contentLength;
    private VerifiableInputStream verification;

    GcmDownloadResult(long contentLength, VerifiableInputStream verification) {
        this.contentLength = contentLength;
        this.verification = verification;
    }

    public long contentLength() {
        return contentLength;
    }

    /** Verifies the ciphertext that was decrypted; does not verify subsequent changes to the sink. */
    public synchronized void verify() throws IOException {
        if (verification == null) {
            throw new IOException("GCM verification handle is closed");
        }
        verification.verify();
    }

    /** Discards the verification state without authenticating the transfer. */
    @Override
    public synchronized void close() {
        verification = null;
    }
}