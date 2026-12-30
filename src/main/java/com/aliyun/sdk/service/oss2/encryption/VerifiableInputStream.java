package com.aliyun.sdk.service.oss2.encryption;

import java.io.IOException;
import java.io.InputStream;

/** A GCM download whose plaintext remains untrusted until {@link #verify()} succeeds. */
public abstract class VerifiableInputStream extends InputStream {
    /** Authenticates the complete download after the stream has been read to EOF. */
    public abstract void verify() throws IOException;

    /** Whether this stream can still be copied from the beginning of the download. */
    protected boolean isAtStart() {
        return false;
    }
}