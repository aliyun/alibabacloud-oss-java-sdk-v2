package com.aliyun.sdk.service.oss2.internal;

import com.aliyun.sdk.service.oss2.AttributeMap;
import com.aliyun.sdk.service.oss2.io.ObservableInputStream;
import com.aliyun.sdk.service.oss2.io.StreamObserver;
import com.aliyun.sdk.service.oss2.signer.SigningContext;
import com.aliyun.sdk.service.oss2.transport.BinaryDataConsumerSupplier;
import com.aliyun.sdk.service.oss2.transport.RequestContext;
import com.aliyun.sdk.service.oss2.transport.ResponseMessage;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

/**
 * Execution context class used to store runtime configuration and state information during request execution
 */
public class ExecuteContext {
    public static final AttributeMap.Key<Boolean> SKIP_RESPONSE_BODY_PREFETCH = new AttributeMap.Key<Boolean>(Boolean.class) {};
    public static final AttributeMap.Key<Boolean> REQUIRE_ASYNC_RESPONSE_CONSUMER = new AttributeMap.Key<Boolean>(Boolean.class) {};
    public static final RequestContext.Key<Boolean> SKIP_RESPONSE_BODY_PREFETCH_CONTEXT_KEY = new RequestContext.Key<Boolean>(Boolean.class) {};

    boolean skipResponseBodyPrefetch;

    /**
     * Maximum number of retry attempts allowed for the current request
     */
    public int retryMaxAttempts;

    /**
     * Timeout duration for a single request attempt
     */
    public Duration requestOnceTimeout;

    /**
     * List of response message handlers used to process {@link ResponseMessage} objects
     */
    public List<Consumer<ResponseMessage>> onResponseMessage;

    /**
     * The context used for signing
     */
    public SigningContext signingContext;

    /**
     * List of observer used to track request’s body
     */
    public List<StreamObserver> requestBodyObserver;

    /**
     * The operation should complete as soon as a response is available and headers are read.
     * It is the streaming mode.
     */
    public Boolean responseHeadersRead;
    public java.util.concurrent.CompletableFuture<Void> asyncRequestCancel;


    public ObservableInputStream observableInputStream;


    public BinaryDataConsumerSupplier dataConsumerSupplier;
    public boolean requireAsyncResponseConsumer;
}
