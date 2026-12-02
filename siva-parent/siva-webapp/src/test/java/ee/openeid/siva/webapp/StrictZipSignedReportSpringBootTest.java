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

package ee.openeid.siva.webapp;

import ee.openeid.siva.SivaWebApplication;
import ee.openeid.siva.validation.security.StrictZipContainerHandler;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import ee.openeid.siva.validation.security.zip.ZipStructure;
import ee.openeid.siva.validation.util.ArrayByteSequence;
import ee.openeid.siva.webapp.StrictZipRestTestSupport.LogCapture;
import ee.openeid.siva.webapp.interceptor.ReportSignatureInterceptor;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.OutputStream;
import java.math.BigInteger;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.validate;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        classes = SivaWebApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "siva.tsl.loader.load-from-cache=true",
                "siva.report.report-signature-enabled=true",
                "siva.signature-service.signature-level=XAdES_BASELINE_B",
                "siva.signature-service.tsp-url=http://127.0.0.1:1/tsp",
                "siva.signature-service.ocsp-url=http://127.0.0.1:1/ocsp"
        }
)
class StrictZipSignedReportSpringBootTest {

    private static final String INTERCEPTOR_LOGGER = ReportSignatureInterceptor.class.getName();

    @TempDir
    private static Path keystoreDirectory;

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private StrictZipContainerHandler strictZipContainerHandler;

    @DynamicPropertySource
    static void reportSigningKeystore(DynamicPropertyRegistry registry) throws Exception {
        String password = UUID.randomUUID().toString();
        Path keystore = writeReportSigningKeystore(keystoreDirectory.resolve("report-signing.p12"), password);
        registry.add("siva.signature-service.pkcs12.path", keystore::toString);
        registry.add("siva.signature-service.pkcs12.password", () -> password);
    }

    @Test
    void detailedReportIsSignedWhileTheStrictHandlerIsRegistered() throws Exception {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii("application/vnd.etsi.asic-e+zip"));
        zip.stored("made-up-data-file.txt", ascii("made-up content"));

        HttpResponse<String> response;
        List<String> interceptorWarningsAndErrors;
        try (LogCapture logCapture = LogCapture.start()) {
            response = validate(port, "test.asice", zip.build(), "Detailed");
            interceptorWarningsAndErrors = logCapture.warningsAndErrors().stream()
                    .filter(event -> event.getLoggerName().equals(INTERCEPTOR_LOGGER))
                    .map(event -> event.getFormattedMessage())
                    .toList();
        }

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(interceptorWarningsAndErrors).isEmpty();
        JsonNode reportSignature = new JsonMapper().readTree(response.body()).path("validationReportSignature");
        assertThat(reportSignature.isString()).isTrue();
        assertThat(reportSignature.asString()).isNotEmpty();
        List<String> signedContainerEntries = strictZipContainerHandler
                .scanArchive(new ArrayByteSequence(Base64.getDecoder().decode(reportSignature.asString())))
                .entries().stream().map(ZipStructure.Entry::name).toList();
        assertThat(signedContainerEntries)
                .contains("mimetype", "validationReport.json")
                .anyMatch(name -> name.startsWith("META-INF/signatures") && name.endsWith(".xml"));
    }

    private static Path writeReportSigningKeystore(Path keystoreFile, String password) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        KeyPair keyPair = generator.generateKeyPair();
        KeyStore keystore = KeyStore.getInstance("PKCS12");
        keystore.load(null, null);
        keystore.setKeyEntry("report-signing", keyPair.getPrivate(), password.toCharArray(),
                new Certificate[]{selfSignedCertificate(keyPair)});
        try (OutputStream out = Files.newOutputStream(keystoreFile)) {
            keystore.store(out, password.toCharArray());
        }
        return keystoreFile;
    }

    private static X509Certificate selfSignedCertificate(KeyPair keyPair) throws Exception {
        X500Name name = new X500Name("CN=SiVa report signing test");
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                name, BigInteger.ONE, Date.from(now.minus(Duration.ofDays(1))), Date.from(now.plus(Duration.ofDays(1))),
                name, keyPair.getPublic()
        );
        return new JcaX509CertificateConverter().getCertificate(
                builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(keyPair.getPrivate())));
    }

}
