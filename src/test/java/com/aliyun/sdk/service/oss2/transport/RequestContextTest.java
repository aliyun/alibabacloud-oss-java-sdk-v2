package com.aliyun.sdk.service.oss2.transport;

import org.junit.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.junit.Assert.*;

public class RequestContextTest {
    private static final RequestContext.Key<String> LABEL = new RequestContext.Key<>(String.class);
    private static final RequestContext.Key<Duration> TIMEOUT = RequestContext.Key.READWRITE_TIMEOUT;

    @Test
    public void mergeKeepsExplicitValuesAndIsolatesBothSources() {
        RequestContext preferred = RequestContext.empty().put(LABEL, "explicit");
        RequestContext fallback = RequestContext.empty()
                .put(LABEL, "fallback").put(TIMEOUT, Duration.ofSeconds(2));
        RequestContext merged = preferred.merge(fallback);

        preferred.put(LABEL, "later");
        fallback.put(TIMEOUT, Duration.ofSeconds(3));
        merged.putIfAbsent(LABEL, "ignored");
        assertEquals("explicit", merged.get(LABEL));
        assertEquals(Duration.ofSeconds(2), merged.get(TIMEOUT));
        assertFalse(preferred.containsKey(TIMEOUT));
        assertEquals("fallback", fallback.get(LABEL));
    }

    @Test
    public void copyComparesByEntriesAndChangesIndependently() {
        RequestContext original = RequestContext.empty().put(LABEL, "original");
        RequestContext copy = original.copy();
        assertEquals(original, copy);
        assertNotEquals(original, null);

        copy.put(LABEL, "changed");
        assertNotEquals(original, copy);
        assertEquals("original", original.get(LABEL));
        copy.put(LABEL, "original").putIfAbsent(TIMEOUT, Duration.ZERO);
        assertNotEquals(original, copy);
        assertEquals(Duration.ZERO, copy.get(TIMEOUT));
        assertNull(original.get(TIMEOUT));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @SuppressWarnings({"rawtypes", "unchecked"})
    void wrongRuntimeTypeIsRejectedOnReadOrCopy(boolean copying) {
        RequestContext.Key raw = LABEL;
        RequestContext context = RequestContext.empty().put(raw, 3);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> {
            if (copying) {
                context.copy();
            } else {
                context.get(LABEL);
            }
        });
        assertTrue(error.getMessage().contains(String.class.getName()));
        assertTrue(error.getMessage().contains(Integer.class.getName()));
    }

    @Test
    public void requestContext() {
        RequestContext ctx = RequestContext.empty();
        assertFalse(ctx.containsKey(RequestContext.Key.HTTP_COMPLETION_OPTION));

        ctx.put(RequestContext.Key.HTTP_COMPLETION_OPTION, RequestContext.HttpCompletionOption.ResponseContentRead);
        assertTrue(ctx.containsKey(RequestContext.Key.HTTP_COMPLETION_OPTION));
        assertSame(RequestContext.HttpCompletionOption.ResponseContentRead, ctx.get(RequestContext.Key.HTTP_COMPLETION_OPTION));

        ctx.put(RequestContext.Key.HTTP_COMPLETION_OPTION, RequestContext.HttpCompletionOption.ResponseHeadersRead);
        assertTrue(ctx.containsKey(RequestContext.Key.HTTP_COMPLETION_OPTION));
        assertSame(RequestContext.HttpCompletionOption.ResponseHeadersRead, ctx.get(RequestContext.Key.HTTP_COMPLETION_OPTION));
    }
}
