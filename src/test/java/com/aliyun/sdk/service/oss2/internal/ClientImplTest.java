package com.aliyun.sdk.service.oss2.internal;

import com.aliyun.sdk.service.oss2.ClientConfiguration;
import com.aliyun.sdk.service.oss2.ClientOptions;
import com.aliyun.sdk.service.oss2.DefaultBaseClientBuilder;
import com.aliyun.sdk.service.oss2.Defaults;
import com.aliyun.sdk.service.oss2.OperationInput;
import com.aliyun.sdk.service.oss2.credentials.AnonymousCredentialsProvider;
import com.aliyun.sdk.service.oss2.credentials.StaticCredentialsProvider;
import com.aliyun.sdk.service.oss2.retry.NopRetryer;
import com.aliyun.sdk.service.oss2.retry.StandardRetryer;
import com.aliyun.sdk.service.oss2.signer.Signer;
import com.aliyun.sdk.service.oss2.signer.SignerV1;
import com.aliyun.sdk.service.oss2.signer.SignerV4;
import com.aliyun.sdk.service.oss2.transport.HttpClient;
import com.aliyun.sdk.service.oss2.transport.HttpClientOptions;
import com.aliyun.sdk.service.oss2.transport.RequestContext;
import com.aliyun.sdk.service.oss2.transport.RequestMessage;
import com.aliyun.sdk.service.oss2.transport.ResponseMessage;
import com.aliyun.sdk.service.oss2.types.AddressStyleType;
import com.aliyun.sdk.service.oss2.types.AuthMethodType;
import org.junit.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.*;

public class ClientImplTest {

    @Test
    public void defaultConfiguration() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        ClientImpl client = new ClientImpl(config);

        // default
        assertEquals("oss", client.options.product());
        assertEquals("cn-hangzhou", client.options.region());
        assertNotNull(client.options.endpoint());
        assertEquals("oss-cn-hangzhou.aliyuncs.com", client.options.endpoint().getHost());
        assertEquals("https", client.options.endpoint().getScheme());

        assertEquals(AddressStyleType.VirtualHosted, client.options.addressStyle());
        assertEquals(AuthMethodType.Header, client.options.authMethod());

        assertThat(client.options.retryer()).isInstanceOf(StandardRetryer.class);
        assertEquals(Defaults.MAX_ATTEMPTS, client.options.retryer().maxAttempts());

        assertThat(client.options.signer()).isInstanceOf(SignerV4.class);
        assertThat(client.options.credentialsProvider()).isInstanceOf(AnonymousCredentialsProvider.class);

        assertNotNull(client.options.httpClient());
        assertNotNull(client.options.additionalHeaders());
        assertEquals(0, client.options.additionalHeaders().size());

        client.close();
    }

    @Test
    public void configSignatureVersion() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();


        // default
        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.signer()).isInstanceOf(SignerV4.class);
        }

        // set to v1
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .signatureVersion("v1")
                .build();
        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.signer()).isInstanceOf(SignerV1.class);
        }

        // set to v4
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .signatureVersion("v4")
                .build();
        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.signer()).isInstanceOf(SignerV4.class);
        }

        // set to any string
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .signatureVersion("any")
                .build();
        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.signer()).isInstanceOf(SignerV4.class);
        }
    }

    @Test
    public void configEndpoint() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        // default
        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertEquals("cn-hangzhou", client.options.region());
            assertNotNull(client.options.endpoint());
            assertEquals("oss-cn-hangzhou.aliyuncs.com", client.options.endpoint().getHost());
            assertEquals("https", client.options.endpoint().getScheme());
        }

        // internal
        config = ClientConfiguration.defaultBuilder()
                .region("cn-shanghai")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .useInternalEndpoint(true)
                .build();
        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertEquals("cn-shanghai", client.options.region());
            assertNotNull(client.options.endpoint());
            assertEquals("oss-cn-shanghai-internal.aliyuncs.com", client.options.endpoint().getHost());
            assertEquals("https", client.options.endpoint().getScheme());
        }

        // accelerate
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .useAccelerateEndpoint(true)
                .build();
        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertEquals("cn-hangzhou", client.options.region());
            assertNotNull(client.options.endpoint());
            assertEquals("oss-accelerate.aliyuncs.com", client.options.endpoint().getHost());
            assertEquals("https", client.options.endpoint().getScheme());
        }

        // dual stack
        config = ClientConfiguration.defaultBuilder()
                .region("cn-shenzhen")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .useDualStackEndpoint(true)
                .build();
        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertEquals("cn-shenzhen", client.options.region());
            assertNotNull(client.options.endpoint());
            assertEquals("cn-shenzhen.oss.aliyuncs.com", client.options.endpoint().getHost());
            assertEquals("https", client.options.endpoint().getScheme());
        }

        // set endpoint
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .endpoint("http://oss-cn-shenzhen.aliyuncs.com")
                .build();
        try (ClientImpl client = new ClientImpl(config)) {
            assertTrue(config.endpoint().isPresent());
            assertEquals("cn-hangzhou", client.options.region());
            assertNotNull(client.options.endpoint());
            assertEquals("oss-cn-shenzhen.aliyuncs.com", client.options.endpoint().getHost());
            assertEquals("http", client.options.endpoint().getScheme());
        }

        // disable ssl
        config = ClientConfiguration.defaultBuilder()
                .region("cn-shanghai")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .useInternalEndpoint(true)
                .disableSsl(true)
                .build();
        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertEquals("cn-shanghai", client.options.region());
            assertNotNull(client.options.endpoint());
            assertEquals("oss-cn-shanghai-internal.aliyuncs.com", client.options.endpoint().getHost());
            assertEquals("http", client.options.endpoint().getScheme());
        }
    }

    @Test
    public void configAddressStyle() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        // default
        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertNotNull(client.options.endpoint());
            assertEquals(AddressStyleType.VirtualHosted, client.options.addressStyle());
        }

        // cname
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .useCName(true)
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertNotNull(client.options.endpoint());
            assertEquals(AddressStyleType.CName, client.options.addressStyle());
        }

        // path-style
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .usePathStyle(true)
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertNotNull(client.options.endpoint());
            assertEquals(AddressStyleType.Path, client.options.addressStyle());
        }

        // virtual-hosted-alias
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .useVirtualHostedAlias(true)
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertNotNull(client.options.endpoint());
            assertEquals(AddressStyleType.VirtualHostedAlias, client.options.addressStyle());
        }

        // path-style takes precedence over virtual-hosted-alias
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .usePathStyle(true)
                .useVirtualHostedAlias(true)
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertEquals(AddressStyleType.Path, client.options.addressStyle());
        }

        // ip endpoint
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .endpoint("http://127.0.0.1")
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertTrue(config.endpoint().isPresent());
            assertNotNull(client.options.endpoint());
            assertEquals(AddressStyleType.Path, client.options.addressStyle());
            assertEquals("127.0.0.1", client.options.endpoint().getHost());
            assertEquals("http", client.options.endpoint().getScheme());
        }
    }

    @Test
    public void buildHostPathAddressStyles() {
        OperationInput input = OperationInput.newBuilder()
                .bucket("bucket")
                .key("key")
                .build();

        assertEquals("bucket.oss-cn-hangzhou.aliyuncs.com/key",
                OssUtils.buildHostPath(input, "oss-cn-hangzhou.aliyuncs.com", AddressStyleType.VirtualHosted));
        assertEquals("oss-cn-hangzhou.aliyuncs.com/bucket/key",
                OssUtils.buildHostPath(input, "oss-cn-hangzhou.aliyuncs.com", AddressStyleType.Path));
        assertEquals("oss-cn-hangzhou.aliyuncs.com/key",
                OssUtils.buildHostPath(input, "oss-cn-hangzhou.aliyuncs.com", AddressStyleType.CName));
        // VirtualHostedAlias is agentic-only, the plain client falls back to virtual-hosted
        assertEquals("bucket.oss-cn-hangzhou.aliyuncs.com/key",
                OssUtils.buildHostPath(input, "oss-cn-hangzhou.aliyuncs.com", AddressStyleType.VirtualHostedAlias));
    }

    @Test
    public void configAuthMethod() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        // default
        try (ClientImpl client = new ClientImpl(config)) {
            assertFalse(config.endpoint().isPresent());
            assertNotNull(client.options.endpoint());
            assertEquals(AuthMethodType.Header, client.options.authMethod());
        }

        // auth query
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        try (ClientImpl client = new ClientImpl(config,
                Collections.singletonList(
                        opt -> opt.toBuilder().authMethod(AuthMethodType.Query).build())
        )) {
            assertFalse(config.endpoint().isPresent());
            assertNotNull(client.options.endpoint());
            assertEquals(AuthMethodType.Query, client.options.authMethod());
        }
    }

    @Test
    public void configProduct() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        // default
        try (ClientImpl client = new ClientImpl(config)) {
            assertEquals("oss", client.options.product());
        }

        // product
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        List<Function<ClientOptions, ClientOptions>> optFnsList = new ArrayList<>();
        optFnsList.add(opt -> opt.toBuilder().product("oss-cloudbox").build());
        try (ClientImpl client = new ClientImpl(config, optFnsList)) {
            assertEquals("oss-cloudbox", client.options.product());
        }
    }

    @Test
    public void configRetryer() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        // default
        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.retryer()).isInstanceOf(StandardRetryer.class);
            assertEquals(Defaults.MAX_ATTEMPTS, client.options.retryer().maxAttempts());
        }

        // set retryer
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .retryer(new NopRetryer())
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.retryer()).isInstanceOf(NopRetryer.class);
            assertEquals(1, client.options.retryer().maxAttempts());
        }

        // set MaxAttempts in retryer
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .retryer(StandardRetryer.newBuilder().maxAttempts(5).build())
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.retryer()).isInstanceOf(StandardRetryer.class);
            assertEquals(5, client.options.retryer().maxAttempts());
        }

        // set MaxAttempts in configuration
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .retryMaxAttempts(6)
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.retryer()).isInstanceOf(StandardRetryer.class);
            assertEquals(6, client.options.retryer().maxAttempts());
        }
    }

    @Test
    public void transportOverridesResolveWithoutChangingEarlierConfigurations() {
        ConfigBuilder builder = new ConfigBuilder();
        ClientConfiguration defaults = builder.build();
        Duration connect = Duration.ofMillis(1250);
        Duration readWrite = Duration.ofSeconds(9);
        ClientConfiguration custom = builder.connectTimeout(connect).readWriteTimeout(readWrite)
                .insecureSkipVerify(true).enabledRedirect(true)
                .proxyHost("http://proxy.example.invalid:8080").proxyFromEnvironment(true).build();
        ClientConfiguration revised = custom.toBuilder().proxyFromEnvironment(false).build();

        HttpClientOptions resolved = builder.toTransportOptions(defaults);
        assertEquals(Duration.ofSeconds(5), resolved.connectTimeout());
        assertEquals(Duration.ofSeconds(20), resolved.readWriteTimeout());
        assertFalse(resolved.insecureSkipVerify());
        assertFalse(resolved.redirectsEnabled());
        assertNull(resolved.proxyHost());
        assertFalse(resolved.proxyFromEnvironment());

        resolved = builder.toTransportOptions(custom);
        assertEquals(connect, resolved.connectTimeout());
        assertEquals(readWrite, resolved.readWriteTimeout());
        assertTrue(resolved.insecureSkipVerify());
        assertTrue(resolved.redirectsEnabled());
        assertEquals("http://proxy.example.invalid:8080", resolved.proxyHost());
        assertTrue(resolved.proxyFromEnvironment());
        HttpClientOptions updated = builder.toTransportOptions(revised);
        assertFalse(updated.proxyFromEnvironment());
        assertEquals(resolved.proxyHost(), updated.proxyHost());
        assertEquals(readWrite, updated.readWriteTimeout());
    }

    @Test
    public void endpointOverridesSurviveBuilderReuse() throws Exception {
        ConfigBuilder builder = new ConfigBuilder().region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider()).httpClient(new HttpClient() {})
                .useAccelerateEndpoint(true).disableSsl(true);
        ClientConfiguration accelerate = builder.build();
        ClientConfiguration dualStack = builder.useDualStackEndpoint(true).build();
        ClientConfiguration explicit = builder.endpoint("https://custom.example.invalid").useCName(true).build();
        try (ClientImpl first = new ClientImpl(accelerate);
             ClientImpl second = new ClientImpl(dualStack);
             ClientImpl third = new ClientImpl(explicit)) {
            assertEquals("http://oss-accelerate.aliyuncs.com", first.options.endpoint().toString());
            assertEquals("http://cn-hangzhou.oss.aliyuncs.com", second.options.endpoint().toString());
            assertEquals("https://custom.example.invalid", third.options.endpoint().toString());
            assertEquals(AddressStyleType.CName, third.options.addressStyle());
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "http://invalid host"})
    void unusableEndpointFailsBeforeSending(String endpoint) throws Exception {
        ClientConfiguration.Builder builder = ClientConfiguration.newBuilder()
                .credentialsProvider(new AnonymousCredentialsProvider()).httpClient(new HttpClient() {});
        if (endpoint != null) {
            builder.endpoint(endpoint);
        }
        try (ClientImpl client = new ClientImpl(builder.build())) {
            OperationInput input = OperationInput.newBuilder().method("GET").build();
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> client.execute(input, null));
            assertEquals("endpoint or region is invalid", error.getMessage());
        }
    }

    private static final class ConfigBuilder extends DefaultBaseClientBuilder<ConfigBuilder, ClientConfiguration> {
        @Override
        protected ClientConfiguration buildClient() {
            return cfgBuilder.build();
        }

        private HttpClientOptions toTransportOptions(ClientConfiguration config) {
            return toHttpClientOptions(config);
        }
    }

    @Test
    public void configHttpClient() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        // default
        try (ClientImpl client = new ClientImpl(config)) {
            assertNotNull(client.options.httpClient());
        }

        // TODO
    }

    @Test
    public void configuredSignerRetryerAndDefaultHeadersTakeEffectOnRequests() throws Exception {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        NopRetryer retryer = new NopRetryer();
        Signer signer = context -> context.getRequest().headers().put("X-Signed", "custom");
        Map<String, String> defaults = new HashMap<>();
        defaults.put("X-Tenant", "configured");
        defaults.put("X-Mode", "default");
        defaults.put("Content-Length", "123");
        defaults.put("X-Empty", "");
        HttpClient transport = new HttpClient() {
            @Override
            public ResponseMessage send(RequestMessage request, RequestContext context) {
                assertEquals("custom", request.headers().get("X-Signed"));
                assertEquals("configured", request.headers().get("X-Tenant"));
                assertEquals("explicit", request.headers().get("X-Mode"));
                assertFalse(request.headers().containsKey("Content-Length"));
                assertFalse(request.headers().containsKey("X-Empty"));
                return ResponseMessage.newBuilder().statusCode(200).build();
            }
        };
        try {
            ClientConfiguration config = new ConfigBuilder().region("cn-hangzhou")
                    .credentialsProvider(new StaticCredentialsProvider("test-key", "test-secret"))
                    .httpClient(transport).signatureVersion("v1").signer(signer)
                    .retryMaxAttempts(7).retryer(retryer).scheduledExecutorService(executor)
                    .defaultRequestHeaders(defaults).build();
            try (ClientImpl client = new ClientImpl(config)) {
                defaults.put("X-Tenant", "changed after build");
                assertSame(retryer, client.options.retryer());
                assertSame(executor, client.innerOptions.getScheduledExecutorService());
                OperationInput input = OperationInput.newBuilder().method("GET").opName("TestOperation").build();
                input.headers().put("x-mode", "explicit");
                assertEquals(200, client.execute(input, null).statusCode());
            }
            assertFalse(executor.isShutdown());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void configUserAgent() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        // default
        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.innerOptions.getUserAgent()).startsWith("alibabacloud-java-sdk-v2/0.");
        }

        // set MaxAttempts in configuration
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .userAgent("my-agent")
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.innerOptions.getUserAgent()).startsWith("alibabacloud-java-sdk-v2/0.");
            assertThat(client.innerOptions.getUserAgent()).endsWith("/my-agent");
        }
    }

    @Test
    public void configCrcCheck() {
    }

    @Test
    public void configAdditionalHeaders() throws Exception {
        ClientConfiguration config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .build();

        // default
        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.additionalHeaders()).hasSize(0);
        }

        //set values
        config = ClientConfiguration.defaultBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(new AnonymousCredentialsProvider())
                .additionalHeaders(Arrays.asList("host", "content-length"))
                .build();

        try (ClientImpl client = new ClientImpl(config)) {
            assertThat(client.options.additionalHeaders()).hasSize(2);
            assertThat(client.options.additionalHeaders()).contains("host", "content-length");
        }
    }
}
