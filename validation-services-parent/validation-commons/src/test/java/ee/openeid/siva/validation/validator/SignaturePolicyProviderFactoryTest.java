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
import ch.qos.logback.classic.Level;
import ee.openeid.siva.validation.configuration.SignaturePolicyDocumentLoaderConfiguration;
import ee.openeid.siva.validation.configuration.SignaturePolicyDocumentLoaderProperties;
import ee.openeid.siva.validation.helper.TestLog;
import eu.europa.esig.dss.model.DSSDocument;
import eu.europa.esig.dss.spi.DSSUtils;
import eu.europa.esig.dss.spi.client.http.Protocol;
import eu.europa.esig.dss.spi.policy.SignaturePolicyProvider;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class SignaturePolicyProviderFactoryTest {

    private static final int MAX_SIZE = 1024;
    private static final byte[] POLICY = "policy document".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SECRET = "secret file content".getBytes(StandardCharsets.UTF_8);
    private static final List<Protocol> HTTP_AND_HTTPS = List.of(Protocol.HTTP, Protocol.HTTPS);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration MAX_DOWNLOAD_DURATION = new SignaturePolicyDocumentLoaderProperties().getMaxDownloadDuration();
    private static final List<String> PROXY_PROPERTIES = List.of("http.proxyHost", "http.proxyPort", "http.nonProxyHosts");
    private static final ExternalResourceWatchdog WATCHDOG = new ExternalResourceWatchdog();

    private final Map<String, String> savedProxyProperties = new HashMap<>();
    private String baseUrl;
    private SignaturePolicyProviderFactory signaturePolicyProviderFactory;

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            // Jetty's gzip holds back flushed chunks until the response ends, which breaks the dribble test
            .options(wireMockConfig().dynamicPort().gzipDisabled(true))
            .configureStaticDsl(true)
            .failOnUnmatchedRequests(true)
            .build();

    @BeforeEach
    void setUp() {
        baseUrl = wireMock.baseUrl();
        signaturePolicyProviderFactory = createFactory(HTTP_AND_HTTPS, READ_TIMEOUT, MAX_DOWNLOAD_DURATION);
        PROXY_PROPERTIES.forEach(name -> savedProxyProperties.put(name, System.getProperty(name)));
    }

    @AfterEach
    void restoreProxyProperties() {
        savedProxyProperties.forEach((name, value) -> {
            if (value == null) {
                System.clearProperty(name);
            } else {
                System.setProperty(name, value);
            }
        });
    }

    @AfterAll
    static void closeWatchdog() {
        WATCHDOG.close();
    }

    @Test
    void create_WhenCalledTwice_ReturnsNewInstances() {
        assertThat(signaturePolicyProviderFactory.create(), not(sameInstance(signaturePolicyProviderFactory.create())));
    }

    @Test
    void getSignaturePolicyByUrl_WhenHttpUrl_ReturnsDocument() {
        stubFor(get("/policy").willReturn(ok().withBody(POLICY)));

        assertThat(download(baseUrl + "/policy"), is(POLICY));
    }

    @Test
    void getSignaturePolicyByUrl_WhenFileUrl_ReturnsNull(@TempDir Path tempDir) throws IOException {
        String url = writeFile(tempDir, POLICY);

        assertThat(signaturePolicyProviderFactory.create().getSignaturePolicyByUrl(url), nullValue());
    }

    @Test
    void getSignaturePolicyByUrl_WhenFileProtocolIsAccepted_ReturnsDocument(@TempDir Path tempDir) throws IOException {
        String url = writeFile(tempDir, POLICY);
        SignaturePolicyProviderFactory fileFactory = createFactory(List.of(Protocol.FILE), READ_TIMEOUT, MAX_DOWNLOAD_DURATION);

        assertThat(DSSUtils.toByteArray(fileFactory.create().getSignaturePolicyByUrl(url)), is(POLICY));
    }

    @Test
    void getSignaturePolicyByUrl_WhenFileIsExactlyMaxSize_ReturnsDocument(@TempDir Path tempDir) throws IOException {
        byte[] content = new byte[MAX_SIZE];
        String url = writeFile(tempDir, content);
        SignaturePolicyProviderFactory fileFactory = createFactory(List.of(Protocol.FILE), READ_TIMEOUT, MAX_DOWNLOAD_DURATION);

        assertThat(DSSUtils.toByteArray(fileFactory.create().getSignaturePolicyByUrl(url)), is(content));
    }

    @Test
    void getSignaturePolicyByUrl_WhenFileIsOverMaxSize_ReturnsNull(@TempDir Path tempDir) throws IOException {
        String url = writeFile(tempDir, new byte[MAX_SIZE + 1]);
        SignaturePolicyProviderFactory fileFactory = createFactory(List.of(Protocol.FILE), READ_TIMEOUT, MAX_DOWNLOAD_DURATION);

        assertThat(fileFactory.create().getSignaturePolicyByUrl(url), nullValue());
    }

    @Test
    void getSignaturePolicyByUrl_WhenLdapProtocolIsAccepted_ReturnsNullWithoutConnecting() throws IOException {
        SignaturePolicyProviderFactory ldapFactory = createFactory(List.of(Protocol.LDAP), READ_TIMEOUT, MAX_DOWNLOAD_DURATION);

        try (ServerSocket ldapServer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ldapServer.setSoTimeout(500);
            String url = "ldap://localhost:" + ldapServer.getLocalPort() + "/cn=policy";

            assertThat(ldapFactory.create().getSignaturePolicyByUrl(url), nullValue());
            assertThrows(SocketTimeoutException.class, ldapServer::accept);
        }
    }

    @Test
    void getSignaturePolicyByUrl_WhenNoProtocolsAccepted_ReturnsNullWithoutRequest() {
        SignaturePolicyProviderFactory factory = createFactory(List.of(), READ_TIMEOUT, MAX_DOWNLOAD_DURATION);

        assertThat(factory.create().getSignaturePolicyByUrl(baseUrl + "/policy"), nullValue());
        verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void getSignaturePolicyByUrl_WhenResponseIsExactlyMaxSize_ReturnsDocument() {
        byte[] body = new byte[MAX_SIZE];
        Arrays.fill(body, (byte) 'a');
        stubFor(get("/exact").willReturn(ok().withBody(body)));

        assertThat(download(baseUrl + "/exact"), is(body));
    }

    @Test
    void getSignaturePolicyByUrl_WhenResponseIsOverMaxSize_ReturnsNull() {
        stubFor(get("/large").willReturn(ok().withBody(new byte[MAX_SIZE + 1])));

        assertThat(signaturePolicyProviderFactory.create().getSignaturePolicyByUrl(baseUrl + "/large"), nullValue());
    }

    @Test
    void getSignaturePolicyByUrl_WhenResponseIsSlowerThanReadTimeout_ReturnsNull() {
        stubFor(get("/slow").willReturn(ok().withBody(POLICY).withFixedDelay(2000)));
        SignaturePolicyProviderFactory slowFactory = createFactory(HTTP_AND_HTTPS, Duration.ofMillis(200), MAX_DOWNLOAD_DURATION);

        assertThat(slowFactory.create().getSignaturePolicyByUrl(baseUrl + "/slow"), nullValue());
    }

    @Test
    void getSignaturePolicyByUrl_WhenResponseIsDribbledPastMaxDownloadDuration_ReturnsNullAtBudget() {
        // Each chunk arrives well within READ_TIMEOUT, so without the budget this would succeed after ~10 s
        Duration budget = Duration.ofSeconds(1);
        stubFor(get("/dribble").willReturn(ok().withBody(POLICY).withChunkedDribbleDelay(POLICY.length, 10_000)));
        SignaturePolicyProviderFactory factory = createFactory(HTTP_AND_HTTPS, READ_TIMEOUT, budget);

        long start = System.nanoTime();
        DSSDocument document = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> factory.create().getSignaturePolicyByUrl(baseUrl + "/dribble"));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(document, nullValue());
        assertThat(elapsed, allOf(greaterThanOrEqualTo(budget), lessThan(budget.plusSeconds(1))));
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void getSignaturePolicyByUrl_WhenRedirectedToHttpUrl_FollowsRedirect(int status) {
        stubFor(get("/redirect").willReturn(aResponse().withStatus(status).withHeader("Location", baseUrl + "/policy")));
        stubFor(get("/policy").willReturn(ok().withBody(POLICY)));

        assertThat(download(baseUrl + "/redirect"), is(POLICY));
        verify(1, getRequestedFor(urlEqualTo("/redirect")));
        verify(1, getRequestedFor(urlEqualTo("/policy")));
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void getSignaturePolicyByUrl_WhenRedirectedToFileUrl_ReturnsNull(int status, @TempDir Path tempDir) throws IOException {
        String fileUrl = writeFile(tempDir, SECRET);
        stubFor(get("/redirect").willReturn(aResponse().withStatus(status).withHeader("Location", fileUrl)));

        assertThat(signaturePolicyProviderFactory.create().getSignaturePolicyByUrl(baseUrl + "/redirect"), nullValue());
        verify(1, getRequestedFor(urlEqualTo("/redirect")));
    }

    @Test
    void getSignaturePolicyByUrl_WhenRedirectChainEndsAtFileUrl_ReturnsNull(@TempDir Path tempDir) throws IOException {
        String fileUrl = writeFile(tempDir, SECRET);
        stubFor(get("/start").willReturn(aResponse().withStatus(302).withHeader("Location", baseUrl + "/middle")));
        stubFor(get("/middle").willReturn(aResponse().withStatus(302).withHeader("Location", fileUrl)));

        assertThat(signaturePolicyProviderFactory.create().getSignaturePolicyByUrl(baseUrl + "/start"), nullValue());
        verify(1, getRequestedFor(urlEqualTo("/start")));
        verify(1, getRequestedFor(urlEqualTo("/middle")));
    }

    @Test
    void getSignaturePolicyByUrl_WhenJvmHttpProxyIsConfigured_SendsRequestThroughProxy() {
        // WireMock acts as the proxy: it receives the absolute-form request for the unresolvable host
        System.setProperty("http.proxyHost", "127.0.0.1");
        System.setProperty("http.proxyPort", String.valueOf(wireMock.getPort()));
        System.setProperty("http.nonProxyHosts", "");
        stubFor(get("/policy").withHeader("Host", equalTo("policy.invalid")).willReturn(ok().withBody(POLICY)));

        assertThat(download("http://policy.invalid/policy"), is(POLICY));
    }

    @Test
    void getSignaturePolicyByUrl_WhenHostMatchesJvmNonProxyHosts_ConnectsDirectly() throws IOException {
        int deadProxyPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            deadProxyPort = socket.getLocalPort();
        }
        System.setProperty("http.proxyHost", "127.0.0.1");
        System.setProperty("http.proxyPort", String.valueOf(deadProxyPort));
        System.setProperty("http.nonProxyHosts", "localhost|127.0.0.1");
        stubFor(get("/policy").willReturn(ok().withBody(POLICY)));

        assertThat(download(baseUrl + "/policy"), is(POLICY));
    }

    @Test
    void getSignaturePolicyByUrl_WhenSameUrlIsRequestedAgain_RequestsItOnceAndReturnsDocumentEachTime() {
        stubFor(get("/policy").willReturn(ok().withBody(POLICY)));
        SignaturePolicyProvider signaturePolicyProvider = signaturePolicyProviderFactory.create();

        for (int i = 0; i < 5; i++) {
            assertThat(DSSUtils.toByteArray(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy")), is(POLICY));
        }

        verify(1, getRequestedFor(urlEqualTo("/policy")));
    }

    @Test
    void getSignaturePolicyByUrl_WhenSameUrlFailedBefore_ReturnsNullWithoutRequest() {
        stubFor(get("/missing").willReturn(aResponse().withStatus(404)));
        TestLog log = new TestLog(SignaturePolicyProvider.class);
        SignaturePolicyProvider signaturePolicyProvider = signaturePolicyProviderFactory.create();

        for (int i = 0; i < 5; i++) {
            assertThat(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/missing"), nullValue());
        }

        verify(1, getRequestedFor(urlEqualTo("/missing")));
        log.verifyLogInOrder(
                event -> event.getLevel() == Level.WARN && event.getThrowableProxy() != null
                        && event.getThrowableProxy().getMessage().startsWith("The download failed earlier in this validation: ")
                        // One line of reason for every signature that refers to the URL, not a stack trace:
                        // their number is not limited
                        && event.getThrowableProxy().getStackTraceElementProxyArray().length == 0
                        && event.getThrowableProxy().getCause() == null,
                IntStream.range(0, 4)
                        .mapToObj(i -> is("Unable to download the signature policy with url '" + baseUrl + "/missing'"))
                        .toArray(Matcher[]::new));
    }

    @Test
    void getSignaturePolicyByUrl_WhenUrlFailedForEarlierProvider_RequestsItAgain() {
        stubFor(get("/missing").willReturn(aResponse().withStatus(404)));

        signaturePolicyProviderFactory.create().getSignaturePolicyByUrl(baseUrl + "/missing");
        signaturePolicyProviderFactory.create().getSignaturePolicyByUrl(baseUrl + "/missing");

        verify(2, getRequestedFor(urlEqualTo("/missing")));
    }

    @Test
    void getSignaturePolicyByUrl_WhenUrlsExceedMaxRequestsPerValidation_DownloadsFirstOnesOnly() {
        stubFor(get(urlMatching("/policy-\\d+")).willReturn(ok().withBody(POLICY)));
        TestLog log = new TestLog(SignaturePolicyProvider.class);
        SignaturePolicyProvider signaturePolicyProvider = signaturePolicyProviderFactory.create();

        for (int i = 1; i <= 3; i++) {
            assertThat(DSSUtils.toByteArray(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-" + i)), is(POLICY));
        }
        for (int i = 4; i <= 10; i++) {
            assertThat(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-" + i), nullValue());
        }

        verify(3, anyRequestedFor(anyUrl()));
        log.verifyLogInOrder(
                event -> event.getLevel() == Level.WARN && event.getThrowableProxy() != null
                        && "The limit of 3 requests per validation has been reached".equals(event.getThrowableProxy().getMessage())
                        // One line of reason for every skipped URL, not a stack trace: their number is not limited
                        && event.getThrowableProxy().getStackTraceElementProxyArray().length == 0,
                IntStream.rangeClosed(4, 10)
                        .mapToObj(i -> is("Unable to download the signature policy with url '" + baseUrl + "/policy-" + i + "'"))
                        .toArray(Matcher[]::new));
    }

    @Test
    void getSignaturePolicyByUrl_WhenMaxRequestsPerValidationIsConfigured_UsesIt() {
        stubFor(get(urlMatching("/policy-\\d+")).willReturn(ok().withBody(POLICY)));
        SignaturePolicyProvider signaturePolicyProvider = createFactory(HTTP_AND_HTTPS, READ_TIMEOUT, MAX_DOWNLOAD_DURATION, 1).create();

        assertThat(DSSUtils.toByteArray(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-1")), is(POLICY));
        assertThat(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-2"), nullValue());

        verify(1, anyRequestedFor(anyUrl()));
    }

    @Test
    void getSignaturePolicyByUrl_WhenSameUrlIsRepeated_CountsItOnce() {
        stubFor(get(urlMatching("/policy-\\d+")).willReturn(ok().withBody(POLICY)));
        SignaturePolicyProvider signaturePolicyProvider = signaturePolicyProviderFactory.create();

        for (int i = 0; i < 5; i++) {
            signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-1");
        }

        assertThat(DSSUtils.toByteArray(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-2")), is(POLICY));
        assertThat(DSSUtils.toByteArray(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-3")), is(POLICY));
        assertThat(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-4"), nullValue());
        // Results downloaded before the limit was reached are still returned
        assertThat(DSSUtils.toByteArray(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-1")), is(POLICY));
        verify(3, anyRequestedFor(anyUrl()));
    }

    @Test
    void getSignaturePolicyByUrl_WhenDownloadsFail_CountsThem() {
        stubFor(get(urlMatching("/missing-\\d+")).willReturn(aResponse().withStatus(404)));
        stubFor(get("/policy").willReturn(ok().withBody(POLICY)));
        SignaturePolicyProvider signaturePolicyProvider = signaturePolicyProviderFactory.create();

        for (int i = 1; i <= 3; i++) {
            signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/missing-" + i);
        }

        assertThat(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy"), nullValue());
        verify(0, getRequestedFor(urlEqualTo("/policy")));
    }

    @Test
    void getSignaturePolicyByUrl_WhenProtocolIsNotAccepted_DoesNotCountUrl(@TempDir Path tempDir) throws IOException {
        stubFor(get(urlMatching("/policy-\\d+")).willReturn(ok().withBody(POLICY)));
        String fileUrl = writeFile(tempDir, SECRET);
        SignaturePolicyProvider signaturePolicyProvider = signaturePolicyProviderFactory.create();

        for (int i = 1; i <= 3; i++) {
            assertThat(signaturePolicyProvider.getSignaturePolicyByUrl(fileUrl + "?" + i), nullValue());
        }

        for (int i = 1; i <= 3; i++) {
            assertThat(DSSUtils.toByteArray(signaturePolicyProvider.getSignaturePolicyByUrl(baseUrl + "/policy-" + i)), is(POLICY));
        }
    }

    @Test
    void getSignaturePolicyByUrl_WhenLimitWasReachedForEarlierProvider_DownloadsAgain() {
        stubFor(get(urlMatching("/policy-\\d+")).willReturn(ok().withBody(POLICY)));
        SignaturePolicyProvider earlierProvider = signaturePolicyProviderFactory.create();
        for (int i = 1; i <= 4; i++) {
            earlierProvider.getSignaturePolicyByUrl(baseUrl + "/policy-" + i);
        }

        assertThat(download(baseUrl + "/policy-4"), is(POLICY));
    }

    @Test
    void getSignaturePolicyByUrl_WhenMaxDownloadDurationPerValidationRunsOut_EndsDownloadAndRequestsNoFurtherUrls() {
        // Each chunk arrives well within READ_TIMEOUT, so without the limits every download would succeed after ~10 s
        Duration maxDownloadDuration = Duration.ofSeconds(1);
        Duration maxDownloadDurationPerValidation = Duration.ofMillis(1200);
        stubFor(get(urlMatching("/dribble-\\d+")).willReturn(ok().withBody(POLICY).withChunkedDribbleDelay(20, 10_000)));
        SignaturePolicyDocumentLoaderProperties properties = new SignaturePolicyDocumentLoaderProperties();
        properties.setConnectTimeout(Duration.ofSeconds(1));
        properties.setReadTimeout(READ_TIMEOUT);
        properties.setMaxDownloadDuration(maxDownloadDuration);
        properties.setMaxDownloadDurationPerValidation(maxDownloadDurationPerValidation);
        SignaturePolicyProvider signaturePolicyProvider = new SignaturePolicyDocumentLoaderConfiguration()
                .signaturePolicyProviderFactory(properties, WATCHDOG).create();

        long start = System.nanoTime();
        for (int i = 1; i <= 3; i++) {
            String url = baseUrl + "/dribble-" + i;
            assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> signaturePolicyProvider.getSignaturePolicyByUrl(url)),
                    nullValue());
        }
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        // Without the limit per validation the second download would end only at 2 x maxDownloadDuration
        assertThat(elapsed, allOf(greaterThanOrEqualTo(maxDownloadDurationPerValidation), lessThan(maxDownloadDuration.multipliedBy(2))));
        verify(0, getRequestedFor(urlEqualTo("/dribble-3")));
    }

    private byte[] download(String url) {
        DSSDocument document = signaturePolicyProviderFactory.create().getSignaturePolicyByUrl(url);
        assertThat("no document downloaded from " + url, document, not(nullValue()));
        return DSSUtils.toByteArray(document);
    }

    private static String writeFile(Path directory, byte[] content) throws IOException {
        return Files.write(directory.resolve("policy.der"), content).toUri().toString();
    }

    private static SignaturePolicyProviderFactory createFactory(List<Protocol> acceptedProtocols, Duration readTimeout,
                                                                Duration maxDownloadDuration) {
        return createFactory(acceptedProtocols, readTimeout, maxDownloadDuration,
                new SignaturePolicyDocumentLoaderProperties().getMaxRequestsPerValidation());
    }

    private static SignaturePolicyProviderFactory createFactory(List<Protocol> acceptedProtocols, Duration readTimeout,
                                                                Duration maxDownloadDuration, int maxRequestsPerValidation) {
        SignaturePolicyDocumentLoaderProperties properties = new SignaturePolicyDocumentLoaderProperties();
        properties.setMaxRequestsPerValidation(maxRequestsPerValidation);
        properties.setAcceptedProtocols(acceptedProtocols);
        properties.setConnectTimeout(Duration.ofSeconds(1));
        properties.setReadTimeout(readTimeout);
        properties.setMaxResponseSize(DataSize.ofBytes(MAX_SIZE));
        properties.setMaxDownloadDuration(maxDownloadDuration);
        return new SignaturePolicyDocumentLoaderConfiguration().signaturePolicyProviderFactory(properties, WATCHDOG);
    }
}
