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

package ee.openeid.validation.service.timemark;

import com.sun.net.httpserver.HttpServer;
import ee.openeid.siva.validation.configuration.AIALoaderConfiguration;
import ee.openeid.siva.validation.configuration.ReportConfigurationProperties;
import ee.openeid.siva.validation.configuration.ZipContainerHandlerConfiguration;
import ee.openeid.siva.validation.document.ValidationDocument;
import ee.openeid.siva.validation.document.report.Reports;
import ee.openeid.siva.validation.document.report.SignatureValidationData;
import ee.openeid.siva.validation.service.signature.policy.ConstraintLoadingSignaturePolicyService;
import ee.openeid.tsl.TSLRefresher;
import ee.openeid.tsl.TSLValidationJobFactory;
import ee.openeid.tsl.configuration.TSLLoaderConfiguration;
import ee.openeid.tsl.configuration.TSLLoaderDefinitionRegisterer;
import ee.openeid.validation.service.timemark.configuration.TimemarkContainerValidationServiceConfiguration;
import ee.openeid.validation.service.timemark.signature.policy.BDOCConfigurationService;
import ee.openeid.validation.service.timemark.signature.policy.BDOCSignaturePolicyService;
import ee.openeid.validation.service.timemark.tsl.TimemarkTrustedListsCertificateSource;
import eu.europa.esig.dss.service.http.proxy.ProxyConfig;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.digidoc4j.Configuration;
import org.digidoc4j.Container;
import org.digidoc4j.ContainerBuilder;
import org.digidoc4j.DigestAlgorithm;
import org.digidoc4j.SignatureBuilder;
import org.digidoc4j.SignatureProfile;
import org.digidoc4j.SignatureToken;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

/**
 * digidoc4j creates an AIA source for every signature of a container: when the container is opened,
 * and in the tasks that validate the signatures when the container is validated at a given time.
 * In both cases the signatures of one validation must share one download budget.
 * <p>
 * {@link SignatureValidationExecutor} runs a signature when digidoc4j requests its result. If digidoc4j
 * stopped requesting the results one by one in the same thread, a validation could wait forever or
 * miss signatures; the timeout and {@code validateDocument_ValidatesEverySignature} fail then.
 */
@SpringBootTest(
        classes = {
                TSLLoaderConfiguration.class,
                TSLLoaderDefinitionRegisterer.class,
                TSLRefresher.class,
                TSLValidationJobFactory.class,
                TimemarkTrustedListsCertificateSource.class,
                TimemarkContainerValidationServiceConfiguration.class,
                TimemarkContainerValidationService.class,
                BDOCSignaturePolicyService.class,
                ConstraintLoadingSignaturePolicyService.class,
                BDOCConfigurationService.class,
                ReportConfigurationProperties.class,
                ProxyConfig.class,
                AIALoaderConfiguration.class,
                ZipContainerHandlerConfiguration.class
        },
        properties = "siva.external-resources.aia.max-requests-per-validation=2"
)
@ActiveProfiles("test")
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TimemarkAIADownloadBudgetTest {

    private static final int SIGNATURES = 3;
    private static final Collection<String> REQUESTS = new ConcurrentLinkedQueue<>();

    private static HttpServer aiaServer;
    private static byte[] containerWithDifferentAiaUrls;
    private static byte[] containerWithSameAiaUrl;

    @Autowired
    private TimemarkContainerValidationService validationService;

    @BeforeAll
    static void startAiaServerAndCreateContainers() throws Exception {
        aiaServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        aiaServer.createContext("/", exchange -> {
            REQUESTS.add(exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        aiaServer.start();
        String baseUrl = "http://127.0.0.1:" + aiaServer.getAddress().getPort();
        containerWithDifferentAiaUrls = createContainer(baseUrl + "/issuer-1", baseUrl + "/issuer-2", baseUrl + "/issuer-3");
        containerWithSameAiaUrl = createContainer(baseUrl + "/issuer", baseUrl + "/issuer", baseUrl + "/issuer");
    }

    @AfterAll
    static void stopAiaServer() {
        aiaServer.stop(0);
    }

    @BeforeEach
    void forgetRequests() {
        // Also the requests made while the containers were signed
        REQUESTS.clear();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void validateDocument_ValidatesEverySignature(boolean atValidationTime) {
        Reports reports = validationService.validateDocument(validationDocument(containerWithSameAiaUrl, atValidationTime));

        // The issuer is unknown, so every signature that digidoc4j validated has errors
        assertThat(reports.getSimpleReport().getValidationConclusion().getSignatures(), hasSize(SIGNATURES));
        assertThat(reports.getSimpleReport().getValidationConclusion().getSignatures().stream()
                .map(SignatureValidationData::getErrors).toList(), everyItem(not(empty())));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void validateDocument_WhenSignaturesHaveDifferentAiaUrls_LimitsRequestsOfContainerNotOfSignature(boolean atValidationTime) {
        Reports reports = validationService.validateDocument(validationDocument(containerWithDifferentAiaUrls, atValidationTime));

        assertThat(reports.getSimpleReport().getValidationConclusion().getSignaturesCount(), is(SIGNATURES));
        assertThat(REQUESTS, hasSize(2));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void validateDocument_WhenSignaturesHaveSameAiaUrl_RequestsItOnceForContainer(boolean atValidationTime) {
        Reports reports = validationService.validateDocument(validationDocument(containerWithSameAiaUrl, atValidationTime));

        assertThat(reports.getSimpleReport().getValidationConclusion().getSignaturesCount(), is(SIGNATURES));
        assertThat(REQUESTS, contains("/issuer"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void validateDocument_WhenContainerIsValidatedAgain_StartsWithNewDownloadBudget(boolean atValidationTime) {
        validationService.validateDocument(validationDocument(containerWithSameAiaUrl, atValidationTime));
        validationService.validateDocument(validationDocument(containerWithSameAiaUrl, atValidationTime));

        assertThat(REQUESTS, contains("/issuer", "/issuer"));
    }

    private static ValidationDocument validationDocument(byte[] container, boolean atValidationTime) {
        ValidationDocument validationDocument = new ValidationDocument();
        validationDocument.setName("container.asice");
        validationDocument.setBytes(container);
        if (atValidationTime) {
            validationDocument.setValidationTime(new Date());
        }
        return validationDocument;
    }

    /** One B_BES signature for each URL; the signer certificate has the URL as its only CA issuers URL. */
    private static byte[] createContainer(String... caIssuersUrls) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair issuerKeyPair = generator.generateKeyPair();
        KeyPair signerKeyPair = generator.generateKeyPair();
        Container container = ContainerBuilder.aContainer(Container.DocumentType.ASICE)
                .withConfiguration(Configuration.of(Configuration.Mode.TEST))
                .withDataFile(new ByteArrayInputStream("test".getBytes(StandardCharsets.UTF_8)), "test.txt", "text/plain")
                .build();
        for (int i = 0; i < caIssuersUrls.length; i++) {
            X509Certificate certificate = createCertificate(signerKeyPair, issuerKeyPair, i + 1, caIssuersUrls[i]);
            container.addSignature(SignatureBuilder.aSignature(container)
                    .withSignatureProfile(SignatureProfile.B_BES)
                    .withSignatureToken(new TestSignatureToken(signerKeyPair, certificate))
                    .invokeSigning());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        container.save(out);
        return out.toByteArray();
    }

    private static X509Certificate createCertificate(KeyPair keyPair, KeyPair issuerKeyPair, int number, String caIssuersUrl) throws Exception {
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                new X500Name("CN=Test Issuer"), BigInteger.valueOf(number),
                Date.from(now.minus(Duration.ofDays(1))), Date.from(now.plus(Duration.ofDays(1))),
                new X500Name("CN=Test Signer " + number), keyPair.getPublic()
        );
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.nonRepudiation));
        builder.addExtension(Extension.authorityInfoAccess, false, new AuthorityInformationAccess(new AccessDescription(
                AccessDescription.id_ad_caIssuers, new GeneralName(GeneralName.uniformResourceIdentifier, caIssuersUrl))));
        return new JcaX509CertificateConverter().getCertificate(
                builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(issuerKeyPair.getPrivate())));
    }

    private record TestSignatureToken(KeyPair keyPair, X509Certificate certificate) implements SignatureToken {

        @Override
        public X509Certificate getCertificate() {
            return certificate;
        }

        @Override
        public byte[] sign(DigestAlgorithm digestAlgorithm, byte[] dataToSign) {
            try {
                Signature signature = Signature.getInstance(digestAlgorithm.name() + "withRSA");
                signature.initSign(keyPair.getPrivate());
                signature.update(dataToSign);
                return signature.sign();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void close() {
            // Nothing to close
        }
    }
}
