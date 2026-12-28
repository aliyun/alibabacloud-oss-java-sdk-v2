package com.aliyun.sdk.service.oss2.utils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FunctionalUtilsTest {
    static Stream<Arguments> failingAdapters() {
        IOException io = new IOException("read failed");
        IllegalStateException unchecked = new IllegalStateException("invalid state");
        return Stream.of(
                Arguments.of("consumer", (Runnable) () -> FunctionalUtils.safeConsumer(value -> {
                    throw io;
                }).accept("value"), UncheckedIOException.class, io),
                Arguments.of("function", (Runnable) () -> FunctionalUtils.safeFunction(value -> {
                    throw unchecked;
                }).apply("value"), IllegalStateException.class, unchecked),
                Arguments.of("runnable", (Runnable) () -> FunctionalUtils.invokeSafely(() -> {
                    throw io;
                }), UncheckedIOException.class, io));
    }

    @ParameterizedTest(name = "{0} preserves failure")
    @MethodSource("failingAdapters")
    void adaptersPreserveFailures(String adapter, Runnable action, Class<? extends RuntimeException> type,
                                 Exception original) {
        RuntimeException failure = assertThrows(type, action::run);
        if (original instanceof RuntimeException) {
            assertThat(failure).isSameAs(original);
        } else {
            assertThat(failure.getCause()).isSameAs(original);
        }
    }

    @Test
    void reflectiveLookupReturnsMethodOrWrapsCheckedFailure() {
        Function<String, Method> lookup = FunctionalUtils.safeFunction(String.class::getMethod);
        assertThat(lookup.apply("length").getReturnType()).isSameAs(int.class);
        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> FunctionalUtils.invokeSafely(() -> String.class.getMethod("missingSdkMethod")));
        assertThat(failure).hasCauseInstanceOf(NoSuchMethodException.class);
    }

    @Test
    void interruptedActionRestoresInterruptStatus() {
        InterruptedException interrupted = new InterruptedException("interrupted");
        try {
            RuntimeException failure = assertThrows(RuntimeException.class,
                    () -> FunctionalUtils.safeRunnable(() -> { throw interrupted; }).run());
            assertThat(failure.getCause()).isSameAs(interrupted);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void adaptersForwardInputAndInvokeSuppliersOnEveryCall() {
        List<String> values = new ArrayList<>();
        FunctionalUtils.<String>safeConsumer(values::add).accept("first");
        Function<String, Integer> size = FunctionalUtils.toFunction(values::size);
        assertThat(size.apply("ignored")).isEqualTo(1);
        FunctionalUtils.invokeSafely(() -> { values.add("second"); });
        assertThat(size.apply("still ignored")).isEqualTo(2);
        assertThat(values).containsExactly("first", "second");
    }
}
