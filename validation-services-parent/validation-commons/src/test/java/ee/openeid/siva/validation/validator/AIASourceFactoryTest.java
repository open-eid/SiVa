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

import ch.qos.logback.classic.Level;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import ee.openeid.siva.validation.configuration.AIALoaderConfiguration;
import ee.openeid.siva.validation.configuration.AIALoaderProperties;
import ee.openeid.siva.validation.helper.TestLog;
import eu.europa.esig.dss.model.x509.CertificateToken;
import eu.europa.esig.dss.service.http.proxy.ProxyConfig;
import eu.europa.esig.dss.spi.DSSUtils;
import eu.europa.esig.dss.spi.client.http.Protocol;
import eu.europa.esig.dss.spi.x509.aia.AIASource;
import eu.europa.esig.dss.spi.x509.aia.DefaultAIASource;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.unit.DataSize;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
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
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class AIASourceFactoryTest {

    private static final List<Protocol> HTTP_AND_HTTPS = List.of(Protocol.HTTP, Protocol.HTTPS);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final ExternalResourceWatchdog WATCHDOG = new ExternalResourceWatchdog();

    private static KeyPair keyPair;
    private static byte[] issuerCertificate;

    private String baseUrl;

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            // Jetty's gzip holds back flushed chunks until the response ends, which breaks the dribble tests
            .options(wireMockConfig().dynamicPort().gzipDisabled(true))
            .configureStaticDsl(true)
            .failOnUnmatchedRequests(true)
            .build();

    @BeforeAll
    static void createIssuerCertificate() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
        issuerCertificate = certificate().getEncoded();
    }

    @AfterAll
    static void closeWatchdog() {
        WATCHDOG.close();
    }

    @BeforeEach
    void setUp() {
        baseUrl = wireMock.baseUrl();
    }

    @Test
    void create_WhenCalledTwice_ReturnsNewInstances() {
        AIASourceFactory factory = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT);

        assertThat(factory.create(), not(sameInstance(factory.create())));
    }

    @Test
    void getCertificatesByAIA_WhenResponseIsExactlyMaxSize_ReturnsIssuer() throws Exception {
        stubFor(get("/issuer.crt.pem").willReturn(ok().withBody(issuerCertificate)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        Set<CertificateToken> certificates = aiaSource.getCertificatesByAIA(certificate(baseUrl + "/issuer.crt.pem"));

        assertThat(certificates, hasSize(1));
        assertThat(certificates.iterator().next().getEncoded(), is(issuerCertificate));
    }

    @Test
    void getCertificatesByAIA_WhenFileUrl_ReturnsEmpty(@TempDir Path tempDir) throws Exception {
        String url = writeIssuerFile(tempDir);
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        assertThat(aiaSource.getCertificatesByAIA(certificate(url)), empty());
    }

    @Test
    void getCertificatesByAIA_WhenFileProtocolIsAccepted_ReturnsIssuer(@TempDir Path tempDir) throws Exception {
        String url = writeIssuerFile(tempDir);
        AIASource aiaSource = createFactory(List.of(Protocol.FILE), issuerCertificate.length, READ_TIMEOUT).create();

        assertThat(aiaSource.getCertificatesByAIA(certificate(url)), hasSize(1));
    }

    @Test
    void getCertificatesByAIA_WhenResponseIsOverMaxSize_ReturnsEmpty() throws Exception {
        stubFor(get("/issuer.crt.pem").willReturn(ok().withBody(issuerCertificate)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length - 1, READ_TIMEOUT).create();

        assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/issuer.crt.pem")), empty());
    }

    @Test
    void getCertificatesByAIA_WhenResponseIsSlowerThanReadTimeout_ReturnsEmpty() throws Exception {
        stubFor(get("/slow/issuer.crt.pem").willReturn(ok().withBody(issuerCertificate).withFixedDelay(2000)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, Duration.ofMillis(200)).create();

        assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/slow/issuer.crt.pem")), empty());
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void getCertificatesByAIA_WhenServerAnswersRetryAfter_DoesNotWaitOrRetry(int status) throws Exception {
        stubFor(get("/busy").willReturn(aResponse().withStatus(status).withHeader("Retry-After", "30")));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();
        CertificateToken certificate = certificate(baseUrl + "/busy");

        Set<CertificateToken> certificates = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> aiaSource.getCertificatesByAIA(certificate));

        assertThat(certificates, empty());
        verify(1, getRequestedFor(urlEqualTo("/busy")));
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void getCertificatesByAIA_WhenRedirectedToHttpUrl_FollowsRedirect(int status) throws Exception {
        stubFor(get("/moved").willReturn(aResponse().withStatus(status).withHeader("Location", baseUrl + "/issuer.crt.pem")));
        stubFor(get("/issuer.crt.pem").willReturn(ok().withBody(issuerCertificate)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/moved")), hasSize(1));
        verify(1, getRequestedFor(urlEqualTo("/moved")));
        verify(1, getRequestedFor(urlEqualTo("/issuer.crt.pem")));
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void getCertificatesByAIA_WhenRedirectedToFileUrl_ReturnsEmpty(int status, @TempDir Path tempDir) throws Exception {
        String fileUrl = writeIssuerFile(tempDir);
        stubFor(get("/redirect").willReturn(aResponse().withStatus(status).withHeader("Location", fileUrl)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/redirect")), empty());
        verify(1, getRequestedFor(urlEqualTo("/redirect")));
    }

    @Test
    void getCertificatesByAIA_WhenRedirectChainEndsAtFileUrl_ReturnsEmpty(@TempDir Path tempDir) throws Exception {
        String fileUrl = writeIssuerFile(tempDir);
        stubFor(get("/start").willReturn(aResponse().withStatus(302).withHeader("Location", baseUrl + "/middle")));
        stubFor(get("/middle").willReturn(aResponse().withStatus(302).withHeader("Location", fileUrl)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/start")), empty());
        verify(1, getRequestedFor(urlEqualTo("/start")));
        verify(1, getRequestedFor(urlEqualTo("/middle")));
    }

    @Test
    void getCertificatesByAIA_WhenErrorResponseHasSlowBody_DoesNotReadIt() throws Exception {
        stubFor(get("/missing").willReturn(aResponse().withStatus(404).withBody(new byte[170]).withChunkedDribbleDelay(10, 10_000)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();
        CertificateToken certificate = certificate(baseUrl + "/missing");

        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> aiaSource.getCertificatesByAIA(certificate)), empty());
    }

    @Test
    void getCertificatesByAIA_WhenResponseIsOverMaxSize_AbortsWithoutReadingRemainingBody() throws Exception {
        // Each chunk alone exceeds the limit. The first arrives after ~1 s and the rest over the
        // next ~9 s, so draining the body instead of aborting the response hits the 5 s timeout.
        // The 1 s chunk interval must stay below READ_TIMEOUT, otherwise the read timeout would
        // end the download and the test would pass even without aborting.
        int maxSize = 16;
        stubFor(get("/oversized").willReturn(ok().withBody(new byte[10 * (maxSize + 1)]).withChunkedDribbleDelay(10, 10_000)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, maxSize, READ_TIMEOUT).create();
        CertificateToken certificate = certificate(baseUrl + "/oversized");

        Set<CertificateToken> certificates = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> aiaSource.getCertificatesByAIA(certificate));

        assertThat(certificates, empty());
    }

    @Test
    void getCertificatesByAIA_WhenResponseIsDribbledPastMaxDownloadDuration_ReturnsEmptyAtBudget() throws Exception {
        // Each chunk arrives well within READ_TIMEOUT, so without the budget this would succeed after ~10 s
        Duration budget = Duration.ofSeconds(1);
        stubFor(get("/dribble").willReturn(ok().withBody(issuerCertificate).withChunkedDribbleDelay(20, 10_000)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT, budget).create();
        CertificateToken certificate = certificate(baseUrl + "/dribble");

        long start = System.nanoTime();
        Set<CertificateToken> certificates = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> aiaSource.getCertificatesByAIA(certificate));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(certificates, empty());
        assertThat(elapsed, allOf(greaterThanOrEqualTo(budget), lessThan(budget.plusSeconds(1))));
    }

    @Test
    void getCertificatesByAIA_WhenCertificatesShareFailingUrl_RequestsItOnce() throws Exception {
        stubFor(get("/missing").willReturn(aResponse().withStatus(404)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        for (int i = 0; i < 5; i++) {
            assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/missing")), empty());
        }

        verify(1, getRequestedFor(urlEqualTo("/missing")));
    }

    @Test
    void getCertificatesByAIA_WhenCertificatesShareUrl_RequestsItOnceAndReturnsIssuerForEach() throws Exception {
        stubFor(get("/issuer.crt.pem").willReturn(ok().withBody(issuerCertificate)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        for (int i = 0; i < 5; i++) {
            assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/issuer.crt.pem")), hasSize(1));
        }

        verify(1, getRequestedFor(urlEqualTo("/issuer.crt.pem")));
    }

    @Test
    void getCertificatesByAIA_WhenUrlFailedForEarlierAiaSource_RequestsItAgain() throws Exception {
        stubFor(get("/missing").willReturn(aResponse().withStatus(404)));
        AIASourceFactory factory = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT);

        factory.create().getCertificatesByAIA(certificate(baseUrl + "/missing"));
        factory.create().getCertificatesByAIA(certificate(baseUrl + "/missing"));

        verify(2, getRequestedFor(urlEqualTo("/missing")));
    }

    @Test
    void getCertificatesByAIA_WhenCertificateHasMoreUrlsThanMaxUrlsPerCertificate_TriesFirstOnesOnlyAndWarns() throws Exception {
        stubFor(get(urlMatching("/missing-\\d+")).willReturn(aResponse().withStatus(404)));
        TestLog log = new TestLog(CaIssuersUrlLimitingAIASource.class);
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();
        CertificateToken certificate = certificate(
                IntStream.rangeClosed(1, 40).mapToObj(i -> baseUrl + "/missing-" + i).toArray(String[]::new));

        assertThat(aiaSource.getCertificatesByAIA(certificate), empty());

        verify(3, anyRequestedFor(anyUrl()));
        for (int i = 1; i <= 3; i++) {
            verify(1, getRequestedFor(urlEqualTo("/missing-" + i)));
        }
        log.verifyLogInOrder(is("Certificate " + certificate.getDSSIdAsString()
                + " has more than 3 distinct CA issuers URLs, only the first 3 are tried"));
    }

    @Test
    void getCertificatesByAIA_WhenCertificateHasMaxUrlsPerCertificate_TriesAllWithoutWarning() throws Exception {
        stubFor(get(urlMatching("/missing-\\d+")).willReturn(aResponse().withStatus(404)));
        TestLog log = new TestLog(CaIssuersUrlLimitingAIASource.class);
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        aiaSource.getCertificatesByAIA(certificate(baseUrl + "/missing-1", baseUrl + "/missing-2", baseUrl + "/missing-3"));

        verify(3, anyRequestedFor(anyUrl()));
        log.verifyLogEmpty();
    }

    @Test
    void getCertificatesByAIA_WhenCertificateRepeatsUrl_DoesNotCountRepeats() throws Exception {
        stubFor(get("/missing").willReturn(aResponse().withStatus(404)));
        stubFor(get("/issuer.crt.pem").willReturn(ok().withBody(issuerCertificate)));
        AIASource aiaSource = createFactory(2, 10).create();
        String repeatedUrl = baseUrl + "/missing";

        Set<CertificateToken> certificates = aiaSource.getCertificatesByAIA(
                certificate(repeatedUrl, repeatedUrl, repeatedUrl, baseUrl + "/issuer.crt.pem"));

        assertThat(certificates, hasSize(1));
        verify(1, getRequestedFor(urlEqualTo("/missing")));
    }

    @Test
    void getCertificatesByAIA_WhenCertificateHasUrlsWithNotAcceptedProtocol_DoesNotCountThem() throws Exception {
        stubFor(get("/issuer.crt.pem").willReturn(ok().withBody(issuerCertificate)));
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        Set<CertificateToken> certificates = aiaSource.getCertificatesByAIA(certificate(
                "ldap://localhost/1", "ldap://localhost/2", "ldap://localhost/3", baseUrl + "/issuer.crt.pem"));

        assertThat(certificates, hasSize(1));
    }

    @Test
    void getCertificatesByAIA_WhenCertificatesExceedMaxRequestsPerValidation_DownloadsFirstOnesOnly() throws Exception {
        stubFor(get(urlMatching("/issuer-\\d+")).willReturn(ok().withBody(issuerCertificate)));
        TestLog log = new TestLog(DefaultAIASource.class);
        AIASource aiaSource = createFactory(HTTP_AND_HTTPS, issuerCertificate.length, READ_TIMEOUT).create();

        for (int i = 1; i <= 10; i++) {
            assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/issuer-" + i)), hasSize(1));
        }
        assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/issuer-11")), empty());

        verify(10, anyRequestedFor(anyUrl()));
        log.verifyLogInOrder(event -> event.getLevel() == Level.WARN, is("Unable to retrieve AIA certificates with URL '"
                + baseUrl + "/issuer-11' : The limit of 10 requests per validation has been reached"));
    }

    @Test
    void getCertificatesByAIA_WhenMaxRequestsPerValidationIsConfigured_UsesItForAllUrlsOfCertificate() throws Exception {
        stubFor(get("/missing").willReturn(aResponse().withStatus(404)));
        AIASource aiaSource = createFactory(3, 1).create();

        assertThat(aiaSource.getCertificatesByAIA(certificate(baseUrl + "/missing", baseUrl + "/issuer.crt.pem")), empty());

        verify(1, anyRequestedFor(anyUrl()));
    }

    @Test
    void getCertificatesByAIA_WhenLimitWasReachedForEarlierAiaSource_DownloadsAgain() throws Exception {
        stubFor(get(urlMatching("/issuer-\\d+")).willReturn(ok().withBody(issuerCertificate)));
        AIASourceFactory factory = createFactory(3, 1);
        AIASource earlierAiaSource = factory.create();
        earlierAiaSource.getCertificatesByAIA(certificate(baseUrl + "/issuer-1"));
        earlierAiaSource.getCertificatesByAIA(certificate(baseUrl + "/issuer-2"));

        assertThat(factory.create().getCertificatesByAIA(certificate(baseUrl + "/issuer-2")), hasSize(1));
    }

    @Test
    void getCertificatesByAIA_WhenMaxDownloadDurationPerValidationRunsOut_EndsDownloadAndTriesNoFurtherUrls() throws Exception {
        // Each chunk arrives well within READ_TIMEOUT, so without the limits every download would succeed after ~10 s
        Duration maxDownloadDuration = Duration.ofSeconds(1);
        Duration maxDownloadDurationPerValidation = Duration.ofMillis(1200);
        stubFor(get(urlMatching("/dribble-\\d+")).willReturn(ok().withBody(issuerCertificate).withChunkedDribbleDelay(20, 10_000)));
        AIASource aiaSource = createFactory(maxDownloadDuration, maxDownloadDurationPerValidation).create();
        CertificateToken certificate = certificate(baseUrl + "/dribble-1", baseUrl + "/dribble-2", baseUrl + "/dribble-3");

        long start = System.nanoTime();
        Set<CertificateToken> certificates = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> aiaSource.getCertificatesByAIA(certificate));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(certificates, empty());
        // Without the limit per validation the second download would end only at 2 x maxDownloadDuration
        assertThat(elapsed, allOf(greaterThanOrEqualTo(maxDownloadDurationPerValidation), lessThan(maxDownloadDuration.multipliedBy(2))));
        verify(0, getRequestedFor(urlEqualTo("/dribble-3")));
    }

    @Test
    void create_WhenCalledInDownloadBudgetScope_AiaSourcesShareResultsAndLimits() throws Exception {
        stubFor(get(urlMatching("/missing-\\d+")).willReturn(aResponse().withStatus(404)));
        AIASourceFactory factory = createFactory(3, 2);

        try (AIADownloadBudgetScope scope = AIADownloadBudgetScope.open()) {
            factory.create().getCertificatesByAIA(certificate(baseUrl + "/missing-1"));
            factory.create().getCertificatesByAIA(certificate(baseUrl + "/missing-1"));
            factory.create().getCertificatesByAIA(certificate(baseUrl + "/missing-2"));
            factory.create().getCertificatesByAIA(certificate(baseUrl + "/missing-3"));
        }

        verify(1, getRequestedFor(urlEqualTo("/missing-1")));
        verify(1, getRequestedFor(urlEqualTo("/missing-2")));
        verify(0, getRequestedFor(urlEqualTo("/missing-3")));
    }

    @Test
    void create_WhenDownloadBudgetScopeHasBeenClosed_AiaSourcesHaveOwnDownloadBudgets() throws Exception {
        stubFor(get("/missing").willReturn(aResponse().withStatus(404)));
        AIASourceFactory factory = createFactory(3, 1);
        try (AIADownloadBudgetScope scope = AIADownloadBudgetScope.open()) {
            factory.create().getCertificatesByAIA(certificate(baseUrl + "/missing"));
        }

        factory.create().getCertificatesByAIA(certificate(baseUrl + "/missing"));
        factory.create().getCertificatesByAIA(certificate(baseUrl + "/missing"));

        verify(3, getRequestedFor(urlEqualTo("/missing")));
    }

    private static String writeIssuerFile(Path directory) throws Exception {
        return Files.write(directory.resolve("issuer.crt.pem"), issuerCertificate).toUri().toString();
    }

    private static CertificateToken certificate(String... caIssuersUrls) throws Exception {
        X500Name name = new X500Name("CN=Test");
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                name, BigInteger.ONE, Date.from(now.minus(Duration.ofDays(1))), Date.from(now.plus(Duration.ofDays(1))),
                name, keyPair.getPublic()
        );
        if (caIssuersUrls.length > 0) {
            builder.addExtension(Extension.authorityInfoAccess, false, new AuthorityInformationAccess(Arrays.stream(caIssuersUrls)
                    .map(url -> new AccessDescription(
                            AccessDescription.id_ad_caIssuers, new GeneralName(GeneralName.uniformResourceIdentifier, url)))
                    .toArray(AccessDescription[]::new)));
        }
        byte[] encoded = builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate())).getEncoded();
        return DSSUtils.loadCertificate(encoded);
    }

    private static AIASourceFactory createFactory(List<Protocol> acceptedProtocols, int maxResponseSize, Duration readTimeout) {
        return createFactory(acceptedProtocols, maxResponseSize, readTimeout, new AIALoaderProperties().getMaxDownloadDuration());
    }

    private static AIASourceFactory createFactory(List<Protocol> acceptedProtocols, int maxResponseSize, Duration readTimeout,
                                                  Duration maxDownloadDuration) {
        AIALoaderProperties properties = new AIALoaderProperties();
        properties.setMaxDownloadDuration(maxDownloadDuration);
        properties.setAcceptedProtocols(acceptedProtocols);
        properties.setConnectTimeout(Duration.ofSeconds(1));
        properties.setReadTimeout(readTimeout);
        properties.setMaxResponseSize(DataSize.ofBytes(maxResponseSize));
        return new AIALoaderConfiguration().aiaSourceFactory(properties, new ProxyConfig(), WATCHDOG);
    }

    private static AIASourceFactory createFactory(Duration maxDownloadDuration, Duration maxDownloadDurationPerValidation) {
        AIALoaderProperties properties = new AIALoaderProperties();
        properties.setConnectTimeout(Duration.ofSeconds(1));
        properties.setReadTimeout(READ_TIMEOUT);
        properties.setMaxDownloadDuration(maxDownloadDuration);
        properties.setMaxDownloadDurationPerValidation(maxDownloadDurationPerValidation);
        return new AIALoaderConfiguration().aiaSourceFactory(properties, new ProxyConfig(), WATCHDOG);
    }

    private static AIASourceFactory createFactory(int maxUrlsPerCertificate, int maxRequestsPerValidation) {
        AIALoaderProperties properties = new AIALoaderProperties();
        properties.setConnectTimeout(Duration.ofSeconds(1));
        properties.setReadTimeout(READ_TIMEOUT);
        properties.setMaxUrlsPerCertificate(maxUrlsPerCertificate);
        properties.setMaxRequestsPerValidation(maxRequestsPerValidation);
        return new AIALoaderConfiguration().aiaSourceFactory(properties, new ProxyConfig(), WATCHDOG);
    }
}
