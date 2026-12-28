package com.aliyun.sdk.service.oss2.io;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.StringWriter;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class MultiWriterTest {

    @ParameterizedTest(name = "collection constructor: {0}")
    @ValueSource(booleans = {false, true})
    void testWriteSlicesAndFlushAndCloseEveryWriter(boolean useCollection) throws IOException {
        StringWriter first = new StringWriter();
        StringWriter second = new StringWriter();
        BufferedWriter firstBranch = new BufferedWriter(first);
        BufferedWriter secondBranch = new BufferedWriter(second);

        try (MultiWriter writer = useCollection
                ? new MultiWriter(Arrays.asList(firstBranch, secondBranch))
                : new MultiWriter(firstBranch, secondBranch)) {
            writer.write('A');
            writer.write(new char[]{'x', 'B', 'C', 'y'}, 1, 2);
            writer.write("xDEy", 1, 2);
            writer.flush();

            assertEquals("ABCDE", first.toString());
            assertEquals("ABCDE", second.toString());
            writer.write('!');
        }

        assertEquals("ABCDE!", first.toString());
        assertEquals("ABCDE!", second.toString());
        assertThrows(IOException.class, () -> firstBranch.write('x'));
        assertThrows(IOException.class, () -> secondBranch.write('x'));
    }
}
