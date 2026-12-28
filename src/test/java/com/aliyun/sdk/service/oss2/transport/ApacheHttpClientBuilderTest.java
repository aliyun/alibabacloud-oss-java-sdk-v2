package com.aliyun.sdk.service.oss2.transport;

import com.aliyun.sdk.service.oss2.transport.apache4client.Apache4HttpClient;
import com.aliyun.sdk.service.oss2.transport.apache5client.Apache5AsyncHttpClient;
import com.aliyun.sdk.service.oss2.transport.apache5client.Apache5HttpClient;
import com.aliyun.sdk.service.oss2.utils.IOUtils;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.nio.PoolingAsyncClientConnectionManager;
import org.apache.hc.client5.http.impl.nio.PoolingAsyncClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.DERBitString;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x509.TBSCertificate;
import org.bouncycastle.asn1.x509.Time;
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@RunWith(Parameterized.class)
public class ApacheHttpClientBuilderTest {
    private static final String LOOPBACK = "127.0.0.1";
    private static final String LOCAL_HOSTNAME = "transport.example.invalid";
    private static final byte[] OK = "ok".getBytes(StandardCharsets.UTF_8);

    private enum Transport { APACHE_4, APACHE_5, APACHE_5_ASYNC }

    @Parameterized.Parameters(name = "{0}")
    public static Transport[] transports() {
        return Transport.values();
    }

    private final Transport transport;

    public ApacheHttpClientBuilderTest(Transport transport) {
        this.transport = transport;
    }

    @Test(timeout = 10000)
    public void customDnsAndConnectionLimitAreUsedByLivePool() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
        AtomicReference<String> host = new AtomicReference<>();
        server.createContext("/", exchange -> {
            host.set(exchange.getRequestHeaders().getFirst("Host"));
            exchange.getResponseHeaders().set("Keep-Alive", "timeout=1");
            respond(exchange, 200, OK);
        });
        server.start();
        try {
            LocalDns dns = new LocalDns();
            HttpClient client = build(defaultOptions().build(), dns, null, null, null);
            try (AutoCloseable ignored = (AutoCloseable) client) {
                ResponseMessage result = send(client, get(url(server, LOCAL_HOSTNAME)), RequestContext.empty());
                assertThat(result.body().toBytes()).containsExactly(OK);
                assertThat(host.get()).isEqualTo(LOCAL_HOSTNAME + ":" + server.getAddress().getPort());
                assertThat(dns.lookups.get()).isPositive();
                switch (transport) {
                    case APACHE_4:
                        org.apache.http.impl.conn.PoolingHttpClientConnectionManager apache4 =
                                (org.apache.http.impl.conn.PoolingHttpClientConnectionManager)
                                        ((Apache4HttpClient) client).getConnectionManager();
                        assertThat(apache4.getMaxTotal()).isEqualTo(3);
                        assertThat(apache4.getDefaultMaxPerRoute()).isEqualTo(3);
                        break;
                    case APACHE_5:
                        org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager apache5 =
                                (org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager)
                                        ((Apache5HttpClient) client).getConnectionManager();
                        assertThat(apache5.getMaxTotal()).isEqualTo(3);
                        assertThat(apache5.getDefaultMaxPerRoute()).isEqualTo(3);
                        break;
                    case APACHE_5_ASYNC:
                        PoolingAsyncClientConnectionManager async = (PoolingAsyncClientConnectionManager)
                                ((Apache5AsyncHttpClient) client).getConnectionManager();
                        assertThat(async.getMaxTotal()).isEqualTo(3);
                        assertThat(async.getDefaultMaxPerRoute()).isEqualTo(3);
                        break;
                }
            }
        } finally {
            server.stop(0);
        }
    }

    @Test(timeout = 10000)
    public void explicitProxyUsesConfiguredCredentialsAfterChallenge() throws Exception {
        HttpServer proxy = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
        AtomicInteger challenges = new AtomicInteger();
        AtomicReference<URI> target = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        proxy.createContext("/", exchange -> {
            target.set(exchange.getRequestURI());
            String header = exchange.getRequestHeaders().getFirst("Proxy-Authorization");
            if (header == null) {
                challenges.incrementAndGet();
                exchange.getResponseHeaders().set("Proxy-Authenticate", "Basic realm=\"loopback\"");
                respond(exchange, 407, OK);
            } else {
                authorization.set(header);
                respond(exchange, 200, OK);
            }
        });
        proxy.start();
        try {
            HttpClientOptions options = defaultOptions()
                    .proxyHost("http://test-user:p%40ss@" + LOOPBACK + ":" + proxy.getAddress().getPort()).build();
            HttpClient client = build(options, new LocalDns(), null, null, null);
            try (AutoCloseable ignored = (AutoCloseable) client) {
                RequestMessage request = get("http://origin.example.invalid/object?query=one");
                assertThat(send(client, request, RequestContext.empty()).statusCode()).isEqualTo(200);
                assertThat(challenges.get()).isEqualTo(1);
                assertThat(target.get()).isEqualTo(request.uri());
                assertThat(authorization.get()).isEqualTo("Basic " + Base64.getEncoder()
                        .encodeToString("test-user:p@ss".getBytes(StandardCharsets.US_ASCII)));
            }
        } finally {
            proxy.stop(0);
        }
    }

    @Test(timeout = 10000)
    public void injectedManagerAndRequestConfigAreUsedAndRequestOverrideWins() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
        server.createContext("/stall", exchange -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        AtomicReference<String> expect = new AtomicReference<>();
        server.createContext("/echo", exchange -> {
            expect.set(exchange.getRequestHeaders().getFirst("Expect"));
            respond(exchange, 200, IOUtils.toByteArray(exchange.getRequestBody()));
        });
        server.start();
        try {
            HttpClient client = withInjectedManagerAndRequestConfig();
            try (AutoCloseable ignored = (AutoCloseable) client) {
                String endpoint = url(server, LOOPBACK);
                byte[] data = "streamed payload".getBytes(StandardCharsets.UTF_8);
                try (ByteArrayInputStream input = new ByteArrayInputStream(data)) {
                    RequestMessage upload = RequestMessage.newBuilder().method("PUT").uri(endpoint + "echo")
                            .body(BinaryData.fromStream(input, (long) data.length)).build();
                    assertThat(send(client, upload, RequestContext.empty()).body().toBytes()).containsExactly(data);
                }
                assertThat(expect.get()).isEqualToIgnoringCase("100-continue");
                RequestContext override = RequestContext.empty()
                        .put(RequestContext.Key.READWRITE_TIMEOUT, Duration.ofMillis(200));
                assertThatThrownBy(() -> send(client, get(endpoint + "stall"), override))
                        .hasRootCauseInstanceOf(SocketTimeoutException.class);
            }
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test(timeout = 10000)
    public void responseHeadersReadBuffersSmallSyncBodiesButIsRejectedOnAsync() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            respond(exchange, 200, OK);
        });
        server.start();
        try {
            HttpClient client = build(defaultOptions().build(), new LocalDns(), null, null, null);
            try (AutoCloseable ignored = (AutoCloseable) client) {
                RequestMessage request = get(url(server, LOOPBACK));
                RequestContext context = RequestContext.empty().put(RequestContext.Key.HTTP_COMPLETION_OPTION,
                        RequestContext.HttpCompletionOption.ResponseHeadersRead);
                if (transport == Transport.APACHE_5_ASYNC) {
                    assertThatThrownBy(() -> send(client, request, context))
                            .hasCauseInstanceOf(UnsupportedOperationException.class);
                    assertThat(requests.get()).isZero();
                } else {
                    ResponseMessage response = send(client, request, context);
                    assertThat(response.body()).isInstanceOf(ByteArrayBinaryData.class);
                    assertThat(response.body().toBytes()).containsExactly(OK);
                    assertThat(requests.get()).isEqualTo(1);
                }
            }
        } finally {
            server.stop(0);
        }
    }

    @Test(timeout = 15000)
    public void customTrustAndHostnameVerifierPermitLocalTlsWhileDefaultVerificationRejects() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        X509Certificate certificate = certificate(keys);
        KeyStore trust = KeyStore.getInstance("JKS");
        trust.load(null, null);
        trust.setCertificateEntry("loopback", certificate);
        char[] password = "test".toCharArray();
        KeyStore identity = KeyStore.getInstance("JKS");
        identity.load(null, null);
        identity.setKeyEntry("loopback", keys.getPrivate(), password, new Certificate[]{certificate});
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(identity, password);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(factory.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.createContext("/", exchange -> respond(exchange, 200, OK));
        server.start();
        try {
            RequestMessage request = get("https://" + LOCAL_HOSTNAME + ":" + server.getAddress().getPort() + "/");
            HttpClient verified = build(defaultOptions().build(), new LocalDns(), null, null, null);
            try (AutoCloseable ignored = (AutoCloseable) verified) {
                assertThatThrownBy(() -> send(verified, request, RequestContext.empty()))
                        .hasCauseInstanceOf(SSLException.class);
            }
            AtomicReference<String> verifiedHost = new AtomicReference<>();
            HostnameVerifier verifier = (host, session) -> {
                verifiedHost.set(host);
                return LOCAL_HOSTNAME.equals(host);
            };
            HttpClient custom = build(defaultOptions().build(), new LocalDns(), trust, rejectingTrustManager(), verifier);
            try (AutoCloseable ignored = (AutoCloseable) custom) {
                assertThat(send(custom, request, RequestContext.empty()).body().toBytes()).containsExactly(OK);
                assertThat(verifiedHost.get()).isEqualTo(LOCAL_HOSTNAME);
            }
            HttpClient insecure = build(defaultOptions().insecureSkipVerify(true).build(), new LocalDns(), null, null, null);
            try (AutoCloseable ignored = (AutoCloseable) insecure) {
                assertThat(send(insecure, request, RequestContext.empty()).statusCode()).isEqualTo(200);
            }
        } finally {
            server.stop(0);
        }
    }

    private HttpClient build(HttpClientOptions options, LocalDns dns, KeyStore trust,
                             X509TrustManager trustManager, HostnameVerifier verifier) {
        KeyManager[] keys = trust == null ? null : new KeyManager[0];
        SecureRandom random = trust == null ? null : new SecureRandom();
        X509TrustManager[] managers = trustManager == null ? null : new X509TrustManager[]{trustManager};
        switch (transport) {
            case APACHE_4:
                return Apache4HttpClient.custom().options(options).dnsResolver(dns::resolve).maxConnections(3)
                        .useReaper(false).idleConnectionTime(60000).connectionRequestTimeout(2000)
                        .keyStore(trust).keyManagers(keys).secureRandom(random).x509TrustManagers(managers)
                        .hostnameVerifier(verifier).build();
            case APACHE_5:
                return Apache5HttpClient.custom().options(options).dnsResolver(dns).maxConnections(3)
                        .useReaper(false).idleConnectionTime(60000).connectionRequestTimeout(2000).connectionTTL(30000)
                        .keyStore(trust).keyManagers(keys).secureRandom(random).x509TrustManagers(managers)
                        .hostnameVerifier(verifier).build();
            default:
                return Apache5AsyncHttpClient.custom().options(options).dnsResolver(dns).maxConnections(3)
                        .connectionRequestTimeout(2000).connectionTTL(30000)
                        .keyStore(trust).keyManagers(keys).secureRandom(random).x509TrustManagers(managers)
                        .hostnameVerifier(verifier).build();
        }
    }

    private HttpClient withInjectedManagerAndRequestConfig() {
        HttpClientOptions options = defaultOptions().build();
        RequestConfig config = RequestConfig.custom().setResponseTimeout(Timeout.ofSeconds(3))
                .setExpectContinueEnabled(true).build();
        switch (transport) {
            case APACHE_4:
                org.apache.http.impl.conn.PoolingHttpClientConnectionManager apache4 =
                        new org.apache.http.impl.conn.PoolingHttpClientConnectionManager();
                Apache4HttpClient client4 = Apache4HttpClient.custom().options(options).useReaper(false)
                        .connectionManager(apache4).requestConfig(org.apache.http.client.config.RequestConfig.custom()
                                .setSocketTimeout(3000).setExpectContinueEnabled(true).build()).build();
                assertThat(client4.getConnectionManager()).isSameAs(apache4);
                return client4;
            case APACHE_5:
                org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager apache5 =
                        PoolingHttpClientConnectionManagerBuilder.create().build();
                Apache5HttpClient client5 = Apache5HttpClient.custom().options(options).useReaper(false)
                        .idleConnectionTime(0).connectionManager(apache5).requestConfig(config).build();
                assertThat(client5.getConnectionManager()).isSameAs(apache5);
                return client5;
            default:
                PoolingAsyncClientConnectionManager async = PoolingAsyncClientConnectionManagerBuilder.create().build();
                Apache5AsyncHttpClient asyncClient = Apache5AsyncHttpClient.custom().options(options)
                        .connectionManager(async).requestConfig(config).build();
                assertThat(asyncClient.getConnectionManager()).isSameAs(async);
                return asyncClient;
        }
    }

    private ResponseMessage send(HttpClient client, RequestMessage request, RequestContext context) throws Exception {
        return transport == Transport.APACHE_5_ASYNC
                ? client.sendAsync(request, context).get(5, TimeUnit.SECONDS) : client.send(request, context);
    }

    private static HttpClientOptions.Builder defaultOptions() {
        return HttpClientOptions.custom().connectTimeout(Duration.ofSeconds(3)).readWriteTimeout(Duration.ofSeconds(3));
    }

    private static String url(HttpServer server, String host) {
        return "http://" + host + ":" + server.getAddress().getPort() + "/";
    }

    private static RequestMessage get(String uri) {
        return RequestMessage.newBuilder().method("GET").uri(uri).build();
    }

    private static void respond(HttpExchange exchange, int status, byte[] bytes) throws IOException {
        try {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        } finally {
            exchange.close();
        }
    }

    private static X509TrustManager rejectingTrustManager() {
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("not trusted by first delegate");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("not trusted by first delegate");
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }

    private static X509Certificate certificate(KeyPair keys) throws Exception {
        X500Name name = new X500Name("CN=" + LOCAL_HOSTNAME);
        AlgorithmIdentifier algorithm = new AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE);
        V3TBSCertificateGenerator generator = new V3TBSCertificateGenerator();
        generator.setSerialNumber(new ASN1Integer(1));
        generator.setIssuer(name);
        generator.setSubject(name);
        generator.setSignature(algorithm);
        generator.setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(keys.getPublic().getEncoded()));
        generator.setStartDate(new Time(Date.from(Instant.now().minus(Duration.ofDays(1)))));
        generator.setEndDate(new Time(Date.from(Instant.now().plus(Duration.ofDays(1)))));
        TBSCertificate tbs = generator.generateTBSCertificate();
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(keys.getPrivate());
        signer.update(tbs.getEncoded());
        byte[] der = new DERSequence(new org.bouncycastle.asn1.ASN1Encodable[]{tbs, algorithm,
                new DERBitString(signer.sign())}).getEncoded();
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
    }

    private static final class LocalDns implements DnsResolver {
        private final AtomicInteger lookups = new AtomicInteger();

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            if (!LOCAL_HOSTNAME.equals(host) && !LOOPBACK.equals(host)) {
                throw new UnknownHostException(host);
            }
            lookups.incrementAndGet();
            return new InetAddress[]{InetAddress.getByAddress(new byte[]{127, 0, 0, 1})};
        }

        @Override
        public String resolveCanonicalHostname(String host) {
            return host;
        }
    }
}
