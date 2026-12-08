/*
 * Copyright 2026 Riigi Infosüsteemi Amet
 *
 * Licensed under the EUPL, Version 1.1 or – as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 * https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the Licence is
 * distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and limitations under the Licence.
 */

package ee.openeid.siva.validation.validator;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import eu.europa.esig.dss.service.http.commons.CommonsDataLoader;
import eu.europa.esig.dss.service.http.proxy.ProxyConfig;
import eu.europa.esig.dss.service.http.proxy.ProxyProperties;
import eu.europa.esig.dss.spi.client.http.Protocol;
import eu.europa.esig.dss.spi.exception.DSSExternalResourceException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.HttpEntity;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.emptyArray;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TimeBoundedDataLoaderTest {

    private static final Duration BUDGET = Duration.ofSeconds(1);
    // Download time per validation, for the tests that are not about it
    private static final Duration LONG_VALIDATION_BUDGET = Duration.ofHours(1);
    // Covers client set-up and scheduling delays on a loaded machine. Without the budget these
    // requests end after 4 s or later, so the upper bound still tells the two apart.
    private static final Duration TOLERANCE = Duration.ofSeconds(1);
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(15);
    // Longer than any single pause in the dribbling servers, so only the budget can end the request
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final List<Protocol> HTTP_AND_HTTPS = List.of(Protocol.HTTP, Protocol.HTTPS);
    private static final int MAX_RESPONSE_SIZE = 2 * 1024 * 1024;
    private static final byte[] CONTENT = "content".getBytes(StandardCharsets.US_ASCII);
    // Resolved by the test DnsResolver only
    private static final String RESOLVED_HOST = "resolved.test";
    // Not routable: connection attempts get no answer and end at the connect timeout
    private static final InetAddress UNRESPONSIVE_ADDRESS = address(10, 255, 255, 1);

    private static final ExternalResourceWatchdog WATCHDOG = new ExternalResourceWatchdog();

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            // Jetty's gzip holds back flushed chunks until the response ends, which breaks the dribble tests
            .options(wireMockConfig().dynamicPort().gzipDisabled(true))
            .configureStaticDsl(true)
            .failOnUnmatchedRequests(true)
            .build();

    private final List<AutoCloseable> resources = new ArrayList<>();
    private String baseUrl;

    @BeforeAll
    static void warmUp() {
        // The first request through HttpClient and WireMock takes about as long as BUDGET
        stubFor(get("/warm-up").willReturn(ok()));
        loader(WATCHDOG, TEST_TIMEOUT, HTTP_AND_HTTPS).get(wireMock.baseUrl() + "/warm-up");
    }

    @BeforeEach
    void setUp() {
        baseUrl = wireMock.baseUrl();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable resource : resources) {
            resource.close();
        }
    }

    @AfterAll
    static void closeWatchdog() {
        WATCHDOG.close();
    }

    @Test
    void get_WhenBodyIsDribbledPastBudget_FailsAtBudget() {
        stubFor(get("/dribble").willReturn(ok().withBody(new byte[100]).withChunkedDribbleDelay(100, 10_000)));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        assertFailsAtBudget(() -> loader.get(baseUrl + "/dribble"));
    }

    @Test
    void get_WhenHeadersAreDribbledPastBudget_FailsAtBudget() throws IOException {
        ScriptedServer server = server(socket -> dribbleHeaders(socket.getOutputStream()));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        assertFailsAtBudget(() -> loader.get(server.url("http")));
    }

    @Test
    void get_WhenWholeResponseIsSentByteByByte_FailsAtBudget() throws IOException {
        // Without the budget this request succeeds after ~4 s: each byte arrives within READ_TIMEOUT
        byte[] response = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.US_ASCII);
        ScriptedServer server = server(socket -> dribble(socket.getOutputStream(), response, 1, 100));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        assertFailsAtBudget(() -> loader.get(server.url("http")));
    }

    @Test
    void get_WhenResponseIsFast_ReturnsContentAndCancelsWatchdogTask() {
        ScheduledThreadPoolExecutor executor = ExternalResourceWatchdog.createExecutor();
        resources.add(executor::shutdownNow);
        stubFor(get("/ok").willReturn(ok().withBody(CONTENT)));
        TimeBoundedDataLoader loader = loader(new ExternalResourceWatchdog(executor), BUDGET, HTTP_AND_HTTPS);

        assertThat(loader.get(baseUrl + "/ok"), is(CONTENT));
        assertThat(executor.getQueue(), empty());
    }

    @Test
    void watchdogClose_WhenTaskIsPending_StillRunsIt() throws InterruptedException {
        ExternalResourceWatchdog watchdog = new ExternalResourceWatchdog();
        CountDownLatch taskRan = new CountDownLatch(1);
        watchdog.schedule(taskRan::countDown, Duration.ofMillis(100));

        watchdog.close();

        assertThat(taskRan.await(5, TimeUnit.SECONDS), is(true));
    }

    @Test
    void get_WhenServerAnswersRetryAfter_DoesNotWaitOrRetry() {
        stubFor(get("/busy").willReturn(aResponse().withStatus(503).withHeader("Retry-After", "30")));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> assertThrows(DSSExternalResourceException.class, () -> loader.get(baseUrl + "/busy")));
        verify(1, getRequestedFor(urlEqualTo("/busy")));
    }

    @Test
    void get_WhenProtocolIsNotAccepted_FailsWithoutStackTrace() {
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        DSSExternalResourceException exception = assertThrows(DSSExternalResourceException.class, () -> loader.get("file:///dev/zero"));

        // DSS logs the failure of every rejected URL with its stack trace, and the number of URLs is not limited
        assertThat(exception.getStackTrace(), emptyArray());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp", "ldap", "gopher", "HTTPX"})
    void get_WhenProtocolIsNotAccepted_RejectsWithoutConnecting(String scheme) throws IOException {
        ScriptedServer server = server(socket -> {});
        String url = server.url(scheme);
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        DSSExternalResourceException exception = assertThrows(DSSExternalResourceException.class, () -> loader.get(url));

        assertThat(exception.getMessage(), is("The requested url protocol is not supported: " + url));
        assertThat(server.connections(), is(0));
    }

    @Test
    void get_WhenFileUrlIsNotAccepted_RejectsIt(@TempDir Path tempDir) throws IOException {
        String url = Files.write(tempDir.resolve("secret.txt"), CONTENT).toUri().toString();
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        DSSExternalResourceException exception = assertThrows(DSSExternalResourceException.class, () -> loader.get(url));

        assertThat(exception.getMessage(), is("The requested url protocol is not supported: " + url));
    }

    @Test
    void get_WhenOnlyHttpIsAccepted_RejectsHttpsUrl() throws IOException {
        // Protocol.HTTP.isTheSame("https://...") is true, the loader must not rely on it
        ScriptedServer server = server(socket -> {});
        String url = server.url("https");
        TimeBoundedDataLoader loader = loader(List.of(Protocol.HTTP));

        assertThrows(DSSExternalResourceException.class, () -> loader.get(url));
        assertThat(server.connections(), is(0));
    }

    @Test
    void get_WhenSchemeDiffersOnlyInCase_AcceptsIt() {
        stubFor(get("/ok").willReturn(ok().withBody(CONTENT)));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        assertThat(loader.get(baseUrl.replaceFirst("^http:", "HTTP:") + "/ok"), is(CONTENT));
    }

    @Test
    void get_WhenRedirectedToNotAcceptedProtocol_DoesNotFollow() throws IOException {
        ScriptedServer httpsServer = server(socket -> {});
        stubFor(get("/redirect").willReturn(aResponse().withStatus(302).withHeader("Location", httpsServer.url("https"))));
        TimeBoundedDataLoader loader = loader(List.of(Protocol.HTTP));

        assertThrows(DSSExternalResourceException.class, () -> loader.get(baseUrl + "/redirect"));
        assertThat(httpsServer.connections(), is(0));
        verify(1, getRequestedFor(urlEqualTo("/redirect")));
    }

    @Test
    void get_WhenRedirectedToAcceptedProtocol_FollowsRedirect() {
        stubFor(get("/redirect").willReturn(aResponse().withStatus(302).withHeader("Location", baseUrl + "/ok")));
        stubFor(get("/ok").willReturn(ok().withBody(CONTENT)));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        assertThat(loader.get(baseUrl + "/redirect"), is(CONTENT));
    }

    @Test
    void get_WhenRedirectChainExceedsLimit_FailsAfterFiveRedirects() {
        for (int i = 0; i < 10; i++) {
            stubFor(get("/hop/" + i).willReturn(aResponse().withStatus(302).withHeader("Location", baseUrl + "/hop/" + (i + 1))));
        }
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        assertThrows(DSSExternalResourceException.class, () -> loader.get(baseUrl + "/hop/0"));
        verify(6, getRequestedFor(urlMatching("/hop/.*")));
    }

    @Test
    void get_WhenLargeResponseArrivesWithinBudget_ReturnsIt() {
        byte[] body = new byte[1024 * 1024];
        stubFor(get("/large").willReturn(ok().withBody(body)));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        assertThat(loader.get(baseUrl + "/large"), is(body));
    }

    @Test
    void get_WhenTlsHandshakeStalls_FailsAtBudgetNotAtConnectTimeout() throws IOException {
        ScriptedServer server = server(socket -> Thread.sleep(TEST_TIMEOUT.toMillis()));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);
        loader.setTimeoutSocket((int) CONNECT_TIMEOUT.toMillis());
        loader.setTimeoutResponse((int) CONNECT_TIMEOUT.toMillis());

        assertFailsAtBudget(() -> loader.get(server.url("https")));
        assertThat(server.connections(), is(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http", "https"})
    void get_WhenDnsLookupOutlastsBudget_FailsWithoutConnecting(String scheme) throws IOException {
        // abort() lands during the lookup, where no socket is bound yet
        ScriptedServer server = server(socket -> Thread.sleep(TEST_TIMEOUT.toMillis()));
        TimeBoundedDataLoader loader = loader(BUDGET.plusMillis(500), InetAddress.getLoopbackAddress());

        assertTimeoutPreemptively(TEST_TIMEOUT,
                () -> assertThrows(DSSExternalResourceException.class, () -> loader.get(server.url(scheme, RESOLVED_HOST))));
        assertThat(server.connections(), is(0));
    }

    @Test
    void get_WhenFirstAddressIsUnresponsive_FailsAtBudgetWithoutTryingNextAddress() throws IOException {
        // abort() only ends the connection attempt to the first address. Without the deadline check
        // HttpClient would connect to the next address and the TLS handshake there would have no budget.
        assumeTrue(isUnresponsive(UNRESPONSIVE_ADDRESS), UNRESPONSIVE_ADDRESS + " does not time out in this network");
        ScriptedServer server = server(socket -> Thread.sleep(TEST_TIMEOUT.toMillis()));
        TimeBoundedDataLoader loader = loader(Duration.ZERO, UNRESPONSIVE_ADDRESS, InetAddress.getLoopbackAddress());

        assertFailsAtBudget(() -> loader.get(server.url("https", RESOLVED_HOST)));
        assertThat(server.connections(), is(0));
    }

    @Test
    void get_WhenAddressIsUnresponsive_FailsAtConnectTimeout() {
        // getConnectionManager() copies the DSS method: the connect timeout must still reach it
        assumeTrue(isUnresponsive(UNRESPONSIVE_ADDRESS), UNRESPONSIVE_ADDRESS + " does not time out in this network");
        Duration connectTimeout = Duration.ofMillis(300);
        TimeBoundedDataLoader loader = loader(Duration.ZERO, UNRESPONSIVE_ADDRESS);
        loader.setTimeoutConnection((int) connectTimeout.toMillis());

        long start = System.nanoTime();
        assertThrows(DSSExternalResourceException.class, () -> loader.get("http://" + RESOLVED_HOST + "/"));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(elapsed, allOf(greaterThanOrEqualTo(connectTimeout), lessThan(BUDGET)));
    }

    @Test
    void get_WhenOnlySocketTimeoutIsSet_FailsAtSocketTimeout() {
        // getConnectionManager() copies the DSS method: the socket timeout must still reach it
        stubFor(get("/slow").willReturn(ok().withBody(CONTENT).withFixedDelay(700)));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);
        loader.setTimeoutResponse(-1);
        loader.setTimeoutSocket(300);

        long start = System.nanoTime();
        assertThrows(DSSExternalResourceException.class, () -> loader.get(baseUrl + "/slow"));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(elapsed, lessThan(BUDGET));
    }

    @Test
    void get_WhenHttpsUrl_UsesTlsSocketStrategyOfLoader() throws IOException {
        // getConnectionManager() copies the DSS method: the TLS set-up of DSS must still reach it
        ScriptedServer server = server(socket -> {});
        TlsSocketStrategy tlsSocketStrategy = (socket, target, port, attachment, context) -> {
            throw new IOException("TLS socket strategy of the loader");
        };
        TimeBoundedDataLoader loader = withTimeouts(new TimeBoundedDataLoader(
                WATCHDOG, BUDGET, MAX_RESPONSE_SIZE, HTTP_AND_HTTPS, longDownloadBudget()) {
            @Override
            protected TlsSocketStrategy getTlsSocketStrategy() {
                return tlsSocketStrategy;
            }
        });

        DSSExternalResourceException exception = assertThrows(DSSExternalResourceException.class, () -> loader.get(server.url("https")));

        assertThat(exception.getMessage(), containsString("TLS socket strategy of the loader"));
    }

    @Test
    void get_WhenTlsHandshakeStallsBehindProxyTunnel_FailsAtBudget() throws IOException {
        // Through a proxy the handshake follows a CONNECT request, on a connection that is already open
        ScriptedServer proxy = server(socket -> {
            readRequestHead(socket.getInputStream());
            socket.getOutputStream().write("HTTP/1.1 200 Connection established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            Thread.sleep(TEST_TIMEOUT.toMillis());
        });
        ProxyProperties proxyProperties = new ProxyProperties();
        proxyProperties.setHost("127.0.0.1");
        proxyProperties.setPort(proxy.port());
        ProxyConfig proxyConfig = new ProxyConfig();
        proxyConfig.setHttpsProperties(proxyProperties);
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);
        loader.setProxyConfig(proxyConfig);
        loader.setTimeoutSocket((int) CONNECT_TIMEOUT.toMillis());
        loader.setTimeoutResponse((int) CONNECT_TIMEOUT.toMillis());

        assertFailsAtBudget(() -> loader.get("https://" + RESOLVED_HOST + "/"));
        assertThat(proxy.connections(), is(1));
    }

    @Test
    void getConnectionManager_HasSameReadableSettingsAsConnectionManagerOfDss() {
        // getConnectionManager() copies the DSS method: the two must not drift apart
        class DssDataLoader extends CommonsDataLoader {
            PoolingHttpClientConnectionManager connectionManager() {
                return (PoolingHttpClientConnectionManager) getConnectionManager();
            }
        }
        DssDataLoader dssLoader = new DssDataLoader();
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);
        for (CommonsDataLoader dataLoader : List.of(dssLoader, loader)) {
            dataLoader.setConnectionsMaxTotal(7);
            dataLoader.setConnectionsMaxPerRoute(3);
        }

        PoolingHttpClientConnectionManager expected = dssLoader.connectionManager();
        resources.add(expected);
        PoolingHttpClientConnectionManager actual = (PoolingHttpClientConnectionManager) loader.getConnectionManager();
        resources.add(actual);

        assertThat(actual.getMaxTotal(), is(expected.getMaxTotal()));
        assertThat(actual.getDefaultMaxPerRoute(), is(expected.getDefaultMaxPerRoute()));
        assertThat(actual.getValidateAfterInactivity(), is(expected.getValidateAfterInactivity()));
    }

    @Test
    void connectionDeadline_WhenDeadlineHasPassed_RefusesToConnectAndToStartTlsHandshake() throws IOException {
        DnsResolver dnsDelegate = mock(DnsResolver.class);
        when(dnsDelegate.resolve("example.com", 443)).thenReturn(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), 443)));
        TlsSocketStrategy tlsDelegate = mock(TlsSocketStrategy.class);
        List<InetSocketAddress> addresses = ConnectionDeadline.dnsResolver(dnsDelegate).resolve("example.com", 443);
        TlsSocketStrategy tlsSocketStrategy = ConnectionDeadline.tlsSocketStrategy(tlsDelegate);

        ConnectionDeadline.set(System.nanoTime() - 1);
        try {
            assertThrows(IllegalStateException.class, () -> addresses.get(0));
            assertThrows(IllegalStateException.class, () -> tlsSocketStrategy.upgrade(null, "example.com", 443, null, null));
        } finally {
            ConnectionDeadline.clear();
        }
        verifyNoInteractions(tlsDelegate);
    }

    @Test
    void connectionDeadline_WhenDeadlineIsAheadOrAbsent_DoesNotInterfere() throws IOException {
        InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 443);
        DnsResolver dnsDelegate = mock(DnsResolver.class);
        when(dnsDelegate.resolve("example.com", 443)).thenReturn(List.of(address));
        SSLSocket sslSocket = mock(SSLSocket.class);
        TlsSocketStrategy tlsDelegate = mock(TlsSocketStrategy.class);
        when(tlsDelegate.upgrade(null, "example.com", 443, null, null)).thenReturn(sslSocket);
        DnsResolver dnsResolver = ConnectionDeadline.dnsResolver(dnsDelegate);
        TlsSocketStrategy tlsSocketStrategy = ConnectionDeadline.tlsSocketStrategy(tlsDelegate);

        ConnectionDeadline.set(System.nanoTime() + BUDGET.toNanos());
        try {
            assertThat(dnsResolver.resolve("example.com", 443), is(List.of(address)));
            assertThat(tlsSocketStrategy.upgrade(null, "example.com", 443, null, null), is(sslSocket));
        } finally {
            ConnectionDeadline.clear();
        }
        assertThat(dnsResolver.resolve("example.com", 443), is(List.of(address)));
        assertThat(tlsSocketStrategy.upgrade(null, "example.com", 443, null, null), is(sslSocket));
    }

    @Test
    void get_WhenBudgetIsExceeded_ReportsBudgetAndUrl() throws IOException {
        ScriptedServer server = server(socket -> dribbleHeaders(socket.getOutputStream()));
        String url = server.url("http");
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        DSSExternalResourceException exception = assertTimeoutPreemptively(TEST_TIMEOUT,
                () -> assertThrows(DSSExternalResourceException.class, () -> loader.get(url)));

        assertThat(exception.getMessage(), allOf(
                containsString(url),
                containsString("Max download duration of " + BUDGET.toMillis() + " ms exceeded"),
                not(containsString("Request aborted"))));
    }

    @Test
    void get_WhenWatchdogFiresAfterResponseWasRead_ReturnsContent() {
        stubFor(get("/ok").willReturn(ok().withBody(CONTENT)));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);
        loader.setHttpClientResponseHandler(new MaxSizeHttpClientResponseHandler(MAX_RESPONSE_SIZE) {
            @Override
            protected byte[] getContent(HttpEntity responseEntity) throws IOException {
                byte[] content = super.getContent(responseEntity);
                sleep(BUDGET.plus(TOLERANCE));
                return content;
            }
        });

        assertThat(loader.get(baseUrl + "/ok"), is(CONTENT));
    }

    @Test
    void get_WhenSameUrlIsRequestedAgain_ReturnsEarlierContentWithoutRequest() {
        stubFor(get("/ok").willReturn(ok().withBody(CONTENT)));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        for (int i = 0; i < 5; i++) {
            assertThat(loader.get(baseUrl + "/ok"), is(CONTENT));
        }

        verify(1, getRequestedFor(urlEqualTo("/ok")));
    }

    @Test
    void get_WhenSameUrlFailedBefore_FailsWithEarlierMessageWithoutRequest() {
        stubFor(get("/missing").willReturn(aResponse().withStatus(404)));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);
        String url = baseUrl + "/missing";
        DSSExternalResourceException failure = assertThrows(DSSExternalResourceException.class, () -> loader.get(url));

        for (int i = 0; i < 4; i++) {
            DSSExternalResourceException again = assertThrows(DSSExternalResourceException.class, () -> loader.get(url));
            assertThat(again.getMessage(), is("The download failed earlier in this validation: " + failure.getMessage()));
            assertThat(again.getStackTrace(), emptyArray());
        }

        verify(1, getRequestedFor(urlEqualTo("/missing")));
    }

    @Test
    void get_WhenUrlsDiffer_RequestsEachOfThem() {
        stubFor(get(urlMatching("/ok\\?.*")).willReturn(ok().withBody(CONTENT)));
        TimeBoundedDataLoader loader = loader(HTTP_AND_HTTPS);

        loader.get(baseUrl + "/ok?1");
        loader.get(baseUrl + "/ok?2");

        verify(1, getRequestedFor(urlEqualTo("/ok?1")));
        verify(1, getRequestedFor(urlEqualTo("/ok?2")));
    }

    @Test
    void get_WhenLoadersHaveSeparateDownloadBudgets_RequestsSameUrlForEach() {
        stubFor(get("/ok").willReturn(ok().withBody(CONTENT)));

        loader(HTTP_AND_HTTPS).get(baseUrl + "/ok");
        loader(HTTP_AND_HTTPS).get(baseUrl + "/ok");

        verify(2, getRequestedFor(urlEqualTo("/ok")));
    }

    @Test
    void get_WhenProtocolIsNotAccepted_DoesNotUseDownloadBudget() {
        // Rejected URLs must not be remembered: their number is not limited
        ValidationDownloadBudget downloadBudget = mock(ValidationDownloadBudget.class);
        TimeBoundedDataLoader loader = new TimeBoundedDataLoader(
                WATCHDOG, BUDGET, MAX_RESPONSE_SIZE, HTTP_AND_HTTPS, downloadBudget);

        assertThrows(DSSExternalResourceException.class, () -> loader.get("ftp://localhost/file"));

        verifyNoInteractions(downloadBudget);
    }

    @Test
    void get_WhenMaxRequestsOfDownloadBudgetIsReached_FailsWithoutRequest() {
        stubFor(get(urlMatching("/ok\\?.*")).willReturn(ok().withBody(CONTENT)));
        TimeBoundedDataLoader loader = withTimeouts(new TimeBoundedDataLoader(
                WATCHDOG, BUDGET, MAX_RESPONSE_SIZE, HTTP_AND_HTTPS, new ValidationDownloadBudget(1, LONG_VALIDATION_BUDGET)));
        loader.get(baseUrl + "/ok?1");

        DSSExternalResourceException exception = assertThrows(DSSExternalResourceException.class, () -> loader.get(baseUrl + "/ok?2"));

        assertThat(exception.getMessage(), is("The limit of 1 requests per validation has been reached"));
        verify(0, getRequestedFor(urlEqualTo("/ok?2")));
    }

    @Test
    void get_WhenDurationOfDownloadBudgetRunsOut_EndsRequestAndMakesNoFurtherRequests() throws IOException {
        ScriptedServer server = server(socket -> dribbleHeaders(socket.getOutputStream()));
        Duration validationBudget = BUDGET.plusMillis(500);
        TimeBoundedDataLoader loader = withTimeouts(new TimeBoundedDataLoader(
                WATCHDOG, BUDGET, MAX_RESPONSE_SIZE, HTTP_AND_HTTPS, new ValidationDownloadBudget(Integer.MAX_VALUE, validationBudget)));
        String url = server.url("http");

        long start = System.nanoTime();
        DSSExternalResourceException first = assertTimeoutPreemptively(TEST_TIMEOUT,
                () -> assertThrows(DSSExternalResourceException.class, () -> loader.get(url + "1")));
        DSSExternalResourceException second = assertTimeoutPreemptively(TEST_TIMEOUT,
                () -> assertThrows(DSSExternalResourceException.class, () -> loader.get(url + "2")));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        DSSExternalResourceException third = assertThrows(DSSExternalResourceException.class, () -> loader.get(url + "3"));

        assertThat(first.getMessage(), containsString("Max download duration of " + BUDGET.toMillis() + " ms exceeded"));
        assertThat(second.getMessage(),
                containsString("Max download duration per validation of " + validationBudget.toMillis() + " ms exceeded"));
        assertThat(elapsed, allOf(greaterThanOrEqualTo(validationBudget), lessThan(validationBudget.plus(TOLERANCE))));
        assertThat(third.getMessage(),
                is("The limit of " + validationBudget.toMillis() + " ms of download time per validation has been reached"));
        assertThat(server.connections(), is(2));
    }

    @Test
    void get_WhenLookupOfRedirectTargetOutlastsBudget_FailsWithoutConnectingToTarget() throws IOException {
        // The budget runs out during the second lookup, which cannot be interrupted
        Duration lookupDelay = Duration.ofMillis(700);
        ScriptedServer target = server(socket -> Thread.sleep(TEST_TIMEOUT.toMillis()));
        stubFor(get("/redirect").willReturn(aResponse().withStatus(302).withHeader("Location", target.url("http", "redirected.test"))));
        TimeBoundedDataLoader loader = loader(lookupDelay, InetAddress.getLoopbackAddress());
        String url = "http://" + RESOLVED_HOST + ":" + wireMock.getPort() + "/redirect";

        long start = System.nanoTime();
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> assertThrows(DSSExternalResourceException.class, () -> loader.get(url)));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        verify(1, getRequestedFor(urlEqualTo("/redirect")));
        assertThat(target.connections(), is(0));
        assertThat(elapsed, allOf(greaterThanOrEqualTo(BUDGET), lessThan(lookupDelay.multipliedBy(2).plus(TOLERANCE))));
    }

    private static void assertFailsAtBudget(Executable call) {
        long start = System.nanoTime();
        assertTimeoutPreemptively(TEST_TIMEOUT, () -> assertThrows(DSSExternalResourceException.class, call));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(elapsed, allOf(greaterThanOrEqualTo(BUDGET), lessThan(BUDGET.plus(TOLERANCE))));
    }

    private static TimeBoundedDataLoader loader(List<Protocol> acceptedProtocols) {
        return loader(WATCHDOG, BUDGET, acceptedProtocols);
    }

    private static TimeBoundedDataLoader loader(ExternalResourceWatchdog watchdog, Duration budget, List<Protocol> acceptedProtocols) {
        return withTimeouts(new TimeBoundedDataLoader(
                watchdog, budget, MAX_RESPONSE_SIZE, acceptedProtocols, longDownloadBudget()));
    }

    /** Loader for which every host name resolves to the given addresses, after the given delay. */
    private static TimeBoundedDataLoader loader(Duration lookupDelay, InetAddress... addresses) {
        DnsResolver dnsResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                try {
                    sleep(lookupDelay);
                } catch (InterruptedIOException e) {
                    throw new UnknownHostException(host);
                }
                return addresses;
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
        return withTimeouts(new TimeBoundedDataLoader(
                WATCHDOG, BUDGET, MAX_RESPONSE_SIZE, HTTP_AND_HTTPS, longDownloadBudget()) {
            @Override
            DnsResolver getDnsResolver() {
                return dnsResolver;
            }
        });
    }

    /** Download budget that does not limit the tests that are not about it. */
    private static ValidationDownloadBudget longDownloadBudget() {
        return new ValidationDownloadBudget(Integer.MAX_VALUE, LONG_VALIDATION_BUDGET);
    }

    private static TimeBoundedDataLoader withTimeouts(TimeBoundedDataLoader loader) {
        loader.setTimeoutConnection((int) CONNECT_TIMEOUT.toMillis());
        loader.setTimeoutResponse((int) READ_TIMEOUT.toMillis());
        loader.setTimeoutSocket((int) READ_TIMEOUT.toMillis());
        return loader;
    }

    private static InetAddress address(int... bytes) {
        try {
            return InetAddress.getByAddress(new byte[] {(byte) bytes[0], (byte) bytes[1], (byte) bytes[2], (byte) bytes[3]});
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static boolean isUnresponsive(InetAddress address) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, 80), 300);
            return false;
        } catch (SocketTimeoutException e) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private ScriptedServer server(Script script) throws IOException {
        ScriptedServer server = new ScriptedServer(script);
        resources.add(server);
        return server;
    }

    /** 99 header lines 200 ms apart (under HttpClient's limit of 100): ~20 s without the budget. */
    private static void dribbleHeaders(OutputStream out) throws IOException, InterruptedException {
        out.write("HTTP/1.1 200 OK\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
        for (int i = 0; i < 99; i++) {
            sleep(Duration.ofMillis(200));
            out.write(("X-Header-" + i + ": value\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
        out.write("Content-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void dribble(OutputStream out, byte[] bytes, int chunkSize, long delayMillis) throws IOException, InterruptedException {
        for (int offset = 0; offset < bytes.length; offset += chunkSize) {
            sleep(Duration.ofMillis(delayMillis));
            out.write(bytes, offset, Math.min(chunkSize, bytes.length - offset));
            out.flush();
        }
    }

    private static void readRequestHead(InputStream in) throws IOException {
        int matched = 0;
        int next;
        while (matched < 4 && (next = in.read()) != -1) {
            matched = next == "\r\n\r\n".charAt(matched) ? matched + 1 : (next == '\r' ? 1 : 0);
        }
    }

    private static void sleep(Duration duration) throws InterruptedIOException {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted");
        }
    }

    @FunctionalInterface
    private interface Script {
        void run(Socket socket) throws IOException, InterruptedException;
    }

    /** Raw TCP server for the phases WireMock cannot slow down: status line, headers and TLS handshake. */
    private static final class ScriptedServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private final AtomicInteger connections = new AtomicInteger();

        ScriptedServer(Script script) throws IOException {
            serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            executor.execute(() -> {
                while (!serverSocket.isClosed()) {
                    try {
                        Socket socket = serverSocket.accept();
                        connections.incrementAndGet();
                        executor.execute(() -> {
                            try (socket) {
                                script.run(socket);
                            } catch (IOException | InterruptedException ignored) {
                                // The client closed the connection or the test ended
                            }
                        });
                    } catch (IOException ignored) {
                        // Server socket closed
                    }
                }
            });
        }

        String url(String scheme) {
            return url(scheme, "127.0.0.1");
        }

        String url(String scheme, String host) {
            return scheme + "://" + host + ":" + serverSocket.getLocalPort() + "/";
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        int connections() {
            return connections.get();
        }

        @Override
        public void close() throws IOException {
            serverSocket.close();
            executor.shutdownNow();
        }
    }
}
