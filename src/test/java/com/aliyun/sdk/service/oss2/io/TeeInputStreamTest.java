package com.aliyun.sdk.service.oss2.io;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tests {@link TeeInputStream}.
 */
public class TeeInputStreamTest {

    private final String ASCII = StandardCharsets.US_ASCII.name();

    private InputStream tee;

    private ByteArrayOutputStream output;

    @BeforeEach
    public void setUp() throws Exception {
        final InputStream input = new ByteArrayInputStream("abc".getBytes(ASCII));
        output = new ByteArrayOutputStream();
        tee = new TeeInputStream(input, output);
    }

    @Test
    void testMarkReset() throws Exception {
        assertEquals('a', tee.read());
        tee.mark(1);
        assertEquals('b', tee.read());
        tee.reset();
        assertEquals('b', tee.read());
        assertEquals('c', tee.read());
        assertEquals(-1, tee.read());
        assertEquals("abbc", output.toString(ASCII));
    }

    @Test
    void testReadEverything() throws Exception {
        assertEquals('a', tee.read());
        assertEquals('b', tee.read());
        assertEquals('c', tee.read());
        assertEquals(-1, tee.read());
        assertEquals("abc", output.toString(ASCII));
    }

    @Test
    void testReadNothing() throws Exception {
        assertEquals("", output.toString(ASCII));
    }

    @Test
    void testReadOneByte() throws Exception {
        assertEquals('a', tee.read());
        assertEquals("a", output.toString(ASCII));
    }

    @Test
    void testReadToArray() throws Exception {
        final byte[] buffer = new byte[8];
        assertEquals(3, tee.read(buffer));
        assertEquals('a', buffer[0]);
        assertEquals('b', buffer[1]);
        assertEquals('c', buffer[2]);
        assertEquals(-1, tee.read(buffer));
        assertEquals("abc", output.toString(ASCII));
    }

    @Test
    void testReadToArrayWithOffset() throws Exception {
        final byte[] buffer = new byte[8];
        assertEquals(3, tee.read(buffer, 4, 4));
        assertEquals('a', buffer[4]);
        assertEquals('b', buffer[5]);
        assertEquals('c', buffer[6]);
        assertEquals(-1, tee.read(buffer, 4, 4));
        assertEquals("abc", output.toString(ASCII));
    }

    @Test
    void testSkip() throws Exception {
        assertEquals('a', tee.read());
        assertEquals(1, tee.skip(1));
        assertEquals('c', tee.read());
        assertEquals(-1, tee.read());
        assertEquals("ac", output.toString(ASCII));
    }

    @Test
    void testReadToMultiOutputStream() throws Exception {
        final InputStream input = new ByteArrayInputStream("abc".getBytes(ASCII));
        ByteArrayOutputStream output1 = new ByteArrayOutputStream();
        ByteArrayOutputStream output2 = new ByteArrayOutputStream();
        TeeInputStream tee1 = new TeeInputStream(input, new MultiOutputStream(output1, output2));

        final byte[] buffer = new byte[8];
        assertEquals(3, tee1.read(buffer));
        assertEquals('a', buffer[0]);
        assertEquals('b', buffer[1]);
        assertEquals('c', buffer[2]);
        assertEquals(-1, tee1.read(buffer));
        assertEquals("abc", output1.toString(ASCII));
        assertEquals("abc", output2.toString(ASCII));
    }

    @Test
    void testReadToBufferedBranchesFlushesAndClosesEveryBranch() throws IOException {
        byte[] payload = {0, (byte) 0xff, 2, 3};
        ByteArrayOutputStream first = new ByteArrayOutputStream();
        ByteArrayOutputStream second = new ByteArrayOutputStream();
        MultiOutputStream branches = new MultiOutputStream(Arrays.asList(
                new BufferedOutputStream(first), new BufferedOutputStream(second)));

        try (TeeInputStream tee = new TeeInputStream(new ByteArrayInputStream(payload), branches, true)) {
            assertEquals(0, tee.read());
            branches.flush();
            assertArrayEquals(new byte[]{0}, first.toByteArray());
            assertArrayEquals(new byte[]{0}, second.toByteArray());

            byte[] buffer = {9, 9, 9, 9, 9};
            assertEquals(3, tee.read(buffer, 1, 4));
            assertArrayEquals(new byte[]{9, (byte) 0xff, 2, 3, 9}, buffer);
            assertEquals(-1, tee.read());
        }

        assertArrayEquals(payload, first.toByteArray());
        assertArrayEquals(payload, second.toByteArray());
    }

    @Test
    void testReadPropagatesBranchWriteFailure() throws IOException {
        IOException failure = new IOException("branch write failed");
        OutputStream broken = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw failure;
            }
        };
        ByteArrayOutputStream first = new ByteArrayOutputStream();
        byte[] payload = {7};
        MultiOutputStream branches = new MultiOutputStream(first, broken);

        try (TeeInputStream tee = new TeeInputStream(new ByteArrayInputStream(payload), branches, true)) {
            assertSame(failure, assertThrows(IOException.class, tee::read));
        }
        assertArrayEquals(payload, first.toByteArray());
    }

}