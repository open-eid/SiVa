/*
 * Copyright 2019 - 2026 Riigi Infosüsteemi Amet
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

package ee.openeid.validation.service.generic;

import com.sun.net.httpserver.HttpServer;
import ee.openeid.siva.validation.document.ValidationDocument;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Matcher;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;

/**
 * Every signature file of a hashcode validation request is validated separately, with its own AIA
 * source and signature policy provider. The signature files of one request must share the download
 * budgets of one validation.
 */
class HashcodeGenericValidationServiceDownloadBudgetTest extends HashcodeGenericValidationServiceTestBase {

    private static final String SIGNATURE_WITH_POLICY_URL = "xades-hashcode-signature-policy-uri-file-dev-zero.xml";
    private static final String SIGNATURE_WITH_AIA_URL = "xades-signature-certificate-aia-url-file-dev-zero.xml";
    private static final String POLICY_URL_IN_SIGNATURE = "file:///dev/zero";
    private static final String CERTIFICATE_IN_SIGNATURE = "(?s)(<ds:X509Certificate>).*?(</ds:X509Certificate>)";
    private static final Collection<String> REQUESTS = new ConcurrentLinkedQueue<>();

    private static HttpServer server;
    private static String baseUrl;
    private static String certificateWithAiaUrl;

    @BeforeAll
    static void startServerAndCreateCertificate() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            REQUESTS.add(exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        certificateWithAiaUrl = createCertificate(baseUrl + "/issuer");
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    @BeforeEach
    void forgetRequests() {
        REQUESTS.clear();
    }

    @Test
    void validate_WhenSignatureFilesHaveSameSignaturePolicyUrl_DownloadsItOnceForRequest() {
        validationService.validate(List.of(
                signatureWithPolicyUrl("/policy"), signatureWithPolicyUrl("/policy"), signatureWithPolicyUrl("/policy")));

        assertThat(REQUESTS, contains("/policy"));
    }

    @Test
    void validate_WhenSignatureFilesHaveDifferentSignaturePolicyUrls_LimitsDownloadsOfRequestNotOfSignatureFile() {
        validationService.validate(List.of(
                signatureWithPolicyUrl("/policy-1"), signatureWithPolicyUrl("/policy-2"), signatureWithPolicyUrl("/policy-3"),
                signatureWithPolicyUrl("/policy-4"), signatureWithPolicyUrl("/policy-5")));

        // max-requests-per-validation of signature policy documents is 3 by default
        assertThat(REQUESTS, contains("/policy-1", "/policy-2", "/policy-3"));
    }

    @Test
    void validate_WhenSignatureFilesHaveSameAiaUrl_DownloadsItOnceForRequest() {
        validationService.validate(List.of(signatureWithAiaUrl(), signatureWithAiaUrl(), signatureWithAiaUrl()));

        assertThat(REQUESTS, contains("/issuer"));
    }

    @Test
    void validate_WhenCalledAgain_StartsWithNewDownloadBudgets() {
        validationService.validate(List.of(signatureWithPolicyUrl("/policy"), signatureWithAiaUrl()));
        validationService.validate(List.of(signatureWithPolicyUrl("/policy"), signatureWithAiaUrl()));

        assertThat(REQUESTS, contains("/policy", "/issuer", "/policy", "/issuer"));
    }

    /** The signature no longer verifies, but its signature policy document is still downloaded. */
    private static ValidationDocument signatureWithPolicyUrl(String path) {
        ValidationDocument validationDocument = buildValidationDocument(SIGNATURE_WITH_POLICY_URL);
        validationDocument.setBytes(textOf(validationDocument)
                .replace(POLICY_URL_IN_SIGNATURE, baseUrl + path)
                .getBytes(StandardCharsets.UTF_8));
        return validationDocument;
    }

    /** The signature no longer verifies, but the issuer of its certificate is still looked for. */
    private static ValidationDocument signatureWithAiaUrl() {
        ValidationDocument validationDocument = buildValidationDocument(SIGNATURE_WITH_AIA_URL);
        validationDocument.setBytes(textOf(validationDocument)
                .replaceFirst(CERTIFICATE_IN_SIGNATURE, "$1" + Matcher.quoteReplacement(certificateWithAiaUrl) + "$2")
                .getBytes(StandardCharsets.UTF_8));
        return validationDocument;
    }

    private static String textOf(ValidationDocument validationDocument) {
        return new String(validationDocument.getBytes(), StandardCharsets.UTF_8);
    }

    /** A certificate of an issuer that is not trusted, with the URL as its only CA issuers URL. */
    private static String createCertificate(String caIssuersUrl) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair issuerKeyPair = generator.generateKeyPair();
        KeyPair signerKeyPair = generator.generateKeyPair();
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                new X500Name("CN=Test Issuer"), BigInteger.ONE,
                Date.from(now.minus(Duration.ofDays(1))), Date.from(now.plus(Duration.ofDays(1))),
                new X500Name("CN=Test Signer"), signerKeyPair.getPublic()
        );
        builder.addExtension(Extension.authorityInfoAccess, false, new AuthorityInformationAccess(new AccessDescription(
                AccessDescription.id_ad_caIssuers, new GeneralName(GeneralName.uniformResourceIdentifier, caIssuersUrl))));
        return Base64.getEncoder().encodeToString(new JcaX509CertificateConverter().getCertificate(
                builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(issuerKeyPair.getPrivate()))).getEncoded());
    }
}
