package com.aliyun.sdk.service.oss2.transport;

import com.aliyun.sdk.service.oss2.transport.apache5client.ByteBufferAsyncEntityProducer;
import com.aliyun.sdk.service.oss2.transport.apache5client.ByteChannelAsyncEntityProducer;
import com.aliyun.sdk.service.oss2.transport.apache5client.ObservableEntityProducer;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.nio.DataStreamChannel;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static java.util.Arrays.asList;
import static org.assertj.core.api.Assertions.assertThat;

public class ByteChannelAsyncEntityProducerTest {
    @Test
    public void fixedLengthStopsBeforeSurplusInputAndFlushesPartialWrites() throws Exception {
        try (ReadableByteChannel source = source("abcdefgh")) {
            ByteChannelAsyncEntityProducer producer = new ByteChannelAsyncEntityProducer(source, 4, 5L);
            PartialSink sink = new PartialSink(2);

            assertThat(producer.isChunked()).isFalse();
            assertThat(producer.getContentLength()).isEqualTo(5);
            producer.produce(sink);
            assertThat(sink.text()).isEqualTo("ab");
            producer.produce(sink);
            assertThat(sink.text()).isEqualTo("abcd");
            assertThat(sink.endings).isZero();
            producer.produce(sink);
            assertThat(sink.text()).isEqualTo("abcde");
            assertThat(sink.endings).isEqualTo(1);

            ByteBuffer leftover = ByteBuffer.allocate(3);
            assertThat(source.read(leftover)).isEqualTo(3);
            assertThat(leftover.array()).containsExactly((byte) 'f', (byte) 'g', (byte) 'h');
        }
    }

    @Test
    public void chunkedBodyKeepsBufferedBytesThroughZeroWritesAndEof() throws Exception {
        try (ReadableByteChannel source = source("abc")) {
            ByteChannelAsyncEntityProducer producer = new ByteChannelAsyncEntityProducer(source, 4, null);
            PartialSink sink = new PartialSink(0);

            assertThat(producer.isChunked()).isTrue();
            assertThat(producer.getContentLength()).isEqualTo(-1);
            producer.produce(sink); // Back pressure: the sink accepts no data yet.
            producer.produce(sink); // Source EOF with buffered data still pending.
            assertThat(sink.text()).isEmpty();
            assertThat(sink.endings).isZero();
            sink.writeLimit = 2;
            producer.produce(sink);
            assertThat(sink.text()).isEqualTo("ab");
            assertThat(sink.endings).isZero();
            producer.produce(sink);
            assertThat(sink.text()).isEqualTo("abc");
            assertThat(sink.endings).isEqualTo(1);
        }
    }

    @Test
    public void zeroLengthFinishesWithoutConsumingSource() throws Exception {
        try (ReadableByteChannel source = source("x")) {
            ByteChannelAsyncEntityProducer producer = new ByteChannelAsyncEntityProducer(source, 0L);
            PartialSink sink = new PartialSink(1);
            producer.produce(sink);
            assertThat(sink.text()).isEmpty();
            assertThat(sink.endings).isEqualTo(1);
            assertThat(source.read(ByteBuffer.allocate(1))).isEqualTo(1);
        }
    }

    @Test
    public void preservesFirstFailureAndDoesNotCloseCallerOwnedChannel() throws Exception {
        try (ReadableByteChannel source = source("x")) {
            ByteChannelAsyncEntityProducer producer = new ByteChannelAsyncEntityProducer(source, null);
            IOException first = new IOException("source failed");
            producer.failed(first);
            producer.failed(new IOException("cleanup failed"));
            assertThat(producer.getException()).isSameAs(first);
            assertThat(source.isOpen()).isTrue();
        }
    }

    @Test
    public void observedBufferNotifiesBothObserversOnlyForBytesAcceptedByTheSink() throws Exception {
        ByteBuffer bytes = ByteBuffer.wrap(new byte[]{'x', 'a', 'b', 'c', 'y'}, 1, 3).slice();
        PartialSink first = new PartialSink(3);
        PartialSink second = new PartialSink(3);
        PartialSink sink = new PartialSink(0);
        ObservableEntityProducer producer = new ObservableEntityProducer(
                new ByteBufferAsyncEntityProducer(bytes, ContentType.APPLICATION_OCTET_STREAM, true),
                asList(first, second));
        List<PartialSink> channels = asList(sink, first, second);

        assertThat(producer.isChunked()).isTrue();
        assertThat(producer.getContentLength()).isEqualTo(3);
        assertThat(producer.getContentType()).isEqualTo("application/octet-stream");
        producer.produce(sink);
        assertThat(first.writes).isZero();
        assertThat(second.writes).isZero();

        sink.writeLimit = 2;
        producer.produce(sink);
        for (PartialSink channel : channels) {
            assertThat(channel.text()).isEqualTo("ab");
            assertThat(channel.endings).isZero();
        }
        producer.produce(sink);
        for (PartialSink channel : channels) {
            assertThat(channel.text()).isEqualTo("abc");
            assertThat(channel.endings).isEqualTo(1);
        }
    }

    @Test
    public void bufferFailureKeepsFirstCauseAndResetsOnlyOnceForReplay() throws Exception {
        ByteBufferAsyncEntityProducer producer = new ByteBufferAsyncEntityProducer(
                ByteBuffer.wrap(new byte[]{'a', 'b', 'c'}), null);
        PartialSink interrupted = new PartialSink(1);
        assertThat(producer.isRepeatable()).isTrue();
        assertThat(producer.isChunked()).isFalse();
        producer.produce(interrupted);
        assertThat(interrupted.text()).isEqualTo("a");
        assertThat(interrupted.endings).isZero();

        IOException first = new IOException("first write failed");
        producer.failed(first);
        PartialSink replay = new PartialSink(2);
        producer.produce(replay);
        assertThat(replay.text()).isEqualTo("ab");
        producer.failed(new IOException("final callback failed"));
        assertThat(producer.getException()).isSameAs(first);
        producer.produce(replay);
        assertThat(replay.text()).isEqualTo("abc");
        assertThat(replay.endings).isEqualTo(1);
    }

    @Test
    public void emptyBufferEndsStreamWithoutCallingWrite() throws Exception {
        ByteBufferAsyncEntityProducer producer = new ByteBufferAsyncEntityProducer(ByteBuffer.allocate(0), null);
        PartialSink sink = new PartialSink(1);
        producer.produce(sink);
        assertThat(sink.writes).isZero();
        assertThat(sink.endings).isEqualTo(1);
    }

    private static ReadableByteChannel source(String value) {
        return Channels.newChannel(new ByteArrayInputStream(value.getBytes(StandardCharsets.US_ASCII)));
    }

    private static final class PartialSink implements DataStreamChannel, ObservableByteChannel {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private int writeLimit;
        private int endings;
        private int writes;
        private boolean open = true;

        private PartialSink(int writeLimit) {
            this.writeLimit = writeLimit;
        }

        @Override
        public int write(ByteBuffer src) {
            writes++;
            int amount = Math.min(src.remaining(), writeLimit);
            for (int i = 0; i < amount; i++) {
                bytes.write(src.get());
            }
            return amount;
        }

        @Override
        public void requestOutput() {
        }

        @Override
        public void endStream() {
            endings++;
        }

        @Override
        public void endStream(List<? extends Header> trailers) {
            endStream();
        }

        @Override
        public void finished() {
            endings++;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close() {
            open = false;
        }

        private String text() {
            return new String(bytes.toByteArray(), StandardCharsets.US_ASCII);
        }
    }
}
