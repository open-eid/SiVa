/*
 * Copyright 2020 - 2026 Riigi Infosüsteemi Amet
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

import ee.openeid.siva.validation.document.ValidationDocument;
import ee.openeid.siva.validation.document.report.ArchiveTimeStamp;
import ee.openeid.siva.validation.document.report.Certificate;
import ee.openeid.siva.validation.document.report.CertificateType;
import ee.openeid.siva.validation.document.report.Reports;
import ee.openeid.siva.validation.document.report.SignatureValidationData;
import ee.openeid.siva.validation.document.report.ValidationConclusion;
import ee.openeid.siva.validation.exception.ValidationServiceException;
import ee.openeid.siva.validation.util.CertUtil;
import eu.europa.esig.dss.enumerations.Indication;
import eu.europa.esig.dss.model.DSSDocument;
import eu.europa.esig.dss.spi.CertificateExtensionsUtils;
import eu.europa.esig.dss.spi.client.http.DataLoader;
import eu.europa.esig.dss.spi.x509.aia.AIASource;
import eu.europa.esig.dss.spi.x509.aia.DefaultAIASource;
import eu.europa.esig.dss.validation.SignedDocumentValidator;
import org.bouncycastle.util.encoders.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class GenericValidationServiceTest extends GenericValidationServiceTestBase {

    private static final String FORBIDDEN_URL = "file:///dev/zero";

    @Test
    void certificatePresent_asice() throws Exception {
        Reports reports = validationService.validateDocument(buildValidationDocument("bdoc21-TS.asice"));
        SignatureValidationData signatureValidationData = reports.getSimpleReport().getValidationConclusion().getSignatures().get(0);
        CertificateFactory cf = CertificateFactory.getInstance("X.509");

        assertEquals(3, signatureValidationData.getCertificates().size());

        Certificate signerCertificate = signatureValidationData.getCertificatesByType(CertificateType.SIGNING).get(0);
        assertEquals("SINIVEE,VEIKO,36706020210", signerCertificate.getCommonName());
        byte[] encodedSigningCertificate = signerCertificate.getContent().getBytes();
        java.security.cert.Certificate signerX509Certificate = cf.generateCertificate(new ByteArrayInputStream(Base64.decode(encodedSigningCertificate)));
        assertEquals("SINIVEE,VEIKO,36706020210", CertUtil.getCommonName((X509Certificate) signerX509Certificate));

        assertEquals("ESTEID-SK 2011", signerCertificate.getIssuer().getCommonName());


        Certificate timestampCertificate = signatureValidationData.getCertificatesByType(CertificateType.SIGNATURE_TIMESTAMP).get(0);
        assertEquals("SK TIMESTAMPING AUTHORITY", timestampCertificate.getCommonName());
        byte[] encodedTimestampCertificate = timestampCertificate.getContent().getBytes();
        java.security.cert.Certificate timestampX509Certificate = cf.generateCertificate(new ByteArrayInputStream(Base64.decode(encodedTimestampCertificate)));
        assertEquals("SK TIMESTAMPING AUTHORITY", CertUtil.getCommonName((X509Certificate) timestampX509Certificate));

        Certificate revocationCertificate = signatureValidationData.getCertificatesByType(CertificateType.REVOCATION).get(0);

        assertEquals("SK OCSP RESPONDER 2011", revocationCertificate.getCommonName());
        byte[] encodedRevocationCertificate = revocationCertificate.getContent().getBytes();
        java.security.cert.Certificate revocationX509Certificate = cf.generateCertificate(new ByteArrayInputStream(Base64.decode(encodedRevocationCertificate)));
        assertEquals("SK OCSP RESPONDER 2011", CertUtil.getCommonName((X509Certificate) revocationX509Certificate));

        assertNull(reports.getSimpleReport().getValidationConclusion().getSignatures().get(0).getInfo().getArchiveTimeStamps());
    }

    @Test
    void certificatePresent_pdf() throws Exception {
        Reports reports = validationService.validateDocument(buildValidationDocument("TEST_ESTEID2018_PAdES_LT_enveloped.pdf"));
        SignatureValidationData signatureValidationData = reports.getSimpleReport().getValidationConclusion().getSignatures().get(0);
        CertificateFactory cf = CertificateFactory.getInstance("X.509");

        assertEquals(3, signatureValidationData.getCertificates().size());

        Certificate signerCertificate = signatureValidationData.getCertificatesByType(CertificateType.SIGNING).get(0);
        assertEquals("JÕEORG,JAAK-KRISTJAN,38001085718", signerCertificate.getCommonName());
        java.security.cert.Certificate signerX509Certificate = cf.generateCertificate(new ByteArrayInputStream(Base64.decode(signerCertificate.getContent().getBytes())));
        assertEquals("JÕEORG,JAAK-KRISTJAN,38001085718", CertUtil.getCommonName((X509Certificate) signerX509Certificate));

        assertEquals("TEST of ESTEID2018", signerCertificate.getIssuer().getCommonName());


        Certificate timestampCertificate = signatureValidationData.getCertificatesByType(CertificateType.SIGNATURE_TIMESTAMP).get(0);
        assertEquals("DEMO SK TIMESTAMPING AUTHORITY 2023E", timestampCertificate.getCommonName());
        java.security.cert.Certificate timestampX509Certificate = cf.generateCertificate(new ByteArrayInputStream(Base64.decode(timestampCertificate.getContent().getBytes())));
        assertEquals("DEMO SK TIMESTAMPING AUTHORITY 2023E", CertUtil.getCommonName((X509Certificate) timestampX509Certificate));

        Certificate revocationCertificate = signatureValidationData.getCertificatesByType(CertificateType.REVOCATION).get(0);
        assertEquals("DEMO of ESTEID-SK 2018 AIA OCSP RESPONDER 2018", revocationCertificate.getCommonName());
        java.security.cert.Certificate revocationX509Certificate = cf.generateCertificate(new ByteArrayInputStream(Base64.decode(revocationCertificate.getContent().getBytes())));
        assertEquals("DEMO of ESTEID-SK 2018 AIA OCSP RESPONDER 2018", CertUtil.getCommonName((X509Certificate) revocationX509Certificate));
    }

    @Test
    void createValidatorFromDocument_ValidationTimeProvided_SignedDocumentValidatorInstantiatedWithValidationTimeSet() {
        try (MockedStatic<SignedDocumentValidator> mockedStaticSignedDocumentValidator = Mockito.mockStatic(SignedDocumentValidator.class)) {
            SignedDocumentValidator validatorMock = Mockito.mock(SignedDocumentValidator.class);
            mockedStaticSignedDocumentValidator.when(() -> SignedDocumentValidator.fromDocument(any(DSSDocument.class))).thenReturn(validatorMock);

            ValidationDocument validationDocument = buildValidationDocument("bdoc21-TS.asice");
            Date validationTime = new Date();
            validationDocument.setValidationTime(validationTime);

            validationService.createValidatorFromDocument(validationDocument, aiaSourceFactory.create(), signaturePolicyProviderFactory.create());

            verify(validatorMock).setValidationTime(validationTime);
        }
    }

    @Test
    void createValidatorFromDocument_ValidationTimeNotProvided_SignedDocumentValidatorInstantiatedWithoutValidationTimeSet() {
        try (MockedStatic<SignedDocumentValidator> mockedStaticSignedDocumentValidator = Mockito.mockStatic(SignedDocumentValidator.class)) {
            SignedDocumentValidator validatorMock = Mockito.mock(SignedDocumentValidator.class);
            mockedStaticSignedDocumentValidator.when(() -> SignedDocumentValidator.fromDocument(any(DSSDocument.class))).thenReturn(validatorMock);

            validationService.createValidatorFromDocument(buildValidationDocument("bdoc21-TS.asice"), aiaSourceFactory.create(), signaturePolicyProviderFactory.create());

            verify(validatorMock, never()).setValidationTime(any(Date.class));
        }
    }

    @Test
    void validateAsiceContainer_ProfileLevelIsLTA_ArchiveTimestampsBlockIsPresent() {
        Reports reports = validationService.validateDocument(buildValidationDocument("valid_asice_lta.asice"));
        ValidationConclusion validationConclusion = reports.getSimpleReport().getValidationConclusion();

        assertThat(validationConclusion.getSignatures().get(0).getInfo().getArchiveTimeStamps(), notNullValue());
        assertThat(validationConclusion.getSignatures().get(0).getInfo().getArchiveTimeStamps(), hasSize(1));

        {
            ArchiveTimeStamp archiveTimeStamp = validationConclusion.getSignatures().get(0).getInfo().getArchiveTimeStamps().get(0);
            assertThat(archiveTimeStamp.getSignedTime(), equalTo("2024-11-13T08:21:07Z"));
            assertThat(archiveTimeStamp.getIndication(), sameInstance(Indication.PASSED));
            assertThat(archiveTimeStamp.getSubIndication(), nullValue());
            assertThat(archiveTimeStamp.getSignedBy(), equalTo("DEMO SK TIMESTAMPING AUTHORITY 2023E"));
            assertThat(archiveTimeStamp.getCountry(), equalTo("EE"));
            assertThat(archiveTimeStamp.getContent(), equalTo(loadTimestampContent("timestamp_content.txt")));
        }
    }

    @MethodSource("documentsWithForbiddenPolicyUrl")
    @ParameterizedTest
    void validateDocument_WhenSignaturePolicyUrlIsFileUrl_RejectsWithoutReading(String file, CapturedOutput output) {
        validationService.validateDocument(buildValidationDocument(file));

        assertThat(output.getAll(), containsString("The requested url protocol is not supported: " + FORBIDDEN_URL));
        assertThat(output.getAll(), not(containsString("An error occurred while reading from url '" + FORBIDDEN_URL + "'")));
    }

    @ParameterizedTest
    @MethodSource("documentsWithForbiddenAiaUrl")
    void validateDocument_WhenCertificateAiaUrlIsFileUrl_DoesNotFetchIt(String file) {
        DefaultAIASource configuredSource = (DefaultAIASource) aiaSourceFactory.create();
        DataLoader dataLoader = Mockito.mock(DataLoader.class);
        configuredSource.setDataLoader(dataLoader);
        AIASource aiaSource = spy(configuredSource);
        validationService.setAiaSourceFactory(() -> aiaSource);

        validationService.validateDocument(buildValidationDocument(file));

        verify(aiaSource, atLeastOnce()).getCertificatesByAIA(argThat(certificate ->
                certificate != null && CertificateExtensionsUtils.getCAIssuersAccessUrls(certificate)
                        .contains(FORBIDDEN_URL)));
        verify(dataLoader, never()).get(FORBIDDEN_URL);
    }

    @Test
    void validateDocument_WhenAiaSourceCannotBeCreated_ThrowsValidationServiceException() {
        IllegalStateException failure = new IllegalStateException("AIA source not available");
        validationService.setAiaSourceFactory(() -> {
            throw failure;
        });

        ValidationServiceException exception = assertThrows(ValidationServiceException.class,
                () -> validationService.validateDocument(new ValidationDocument()));

        assertThat(exception.getCause(), sameInstance(failure));
    }

    @ParameterizedTest
    @MethodSource("timestampProvider")
    void validateAsiceContainer_ProfileLevelIsLTA_ArchiveTimestampsBlockIsPresentForMultipleTimestamps(String signedTime, String expectedContent, int iterator) {
        Reports reports = validationService.validateDocument(buildValidationDocument("test_lta_multiple_timestamps.asice"));
        ValidationConclusion validationConclusion = reports.getSimpleReport().getValidationConclusion();

        List<ArchiveTimeStamp> archiveTimeStamps = validationConclusion.getSignatures().get(0).getInfo().getArchiveTimeStamps();

        assertThat(archiveTimeStamps, notNullValue());
        assertThat(archiveTimeStamps, hasSize(10));

        {
            ArchiveTimeStamp archiveTimeStamp = archiveTimeStamps.get(iterator);
            assertThat(archiveTimeStamp.getSignedTime(), equalTo(signedTime));
            assertThat(archiveTimeStamp.getIndication(), sameInstance(Indication.PASSED));
            assertThat(archiveTimeStamp.getSubIndication(), nullValue());
            assertThat(archiveTimeStamp.getSignedBy(), equalTo("DEMO SK TIMESTAMPING AUTHORITY 2023E"));
            assertThat(archiveTimeStamp.getCountry(), equalTo("EE"));
            assertThat(archiveTimeStamp.getContent(), equalTo(expectedContent));
        }
    }

    private static String loadTimestampContent(String filename) {
        try {
            return Files.readString(Path.of("src/test/resources/test-files/" + filename));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> loadContentsFromJson() {
        JsonMapper jsonMapper = new JsonMapper();
        Map<String, List<String>> jsonMap = jsonMapper.readValue(
                new File("src/test/resources/test-files/multiple_timestamp_content.json"),
                new TypeReference<>() {}
        );
        return jsonMap.get("timestampContents");
    }

    private static Stream<Arguments> timestampProvider() throws Exception {
        List<String> expectedContents = loadContentsFromJson();

        List<String> signedTimes = List.of(
                "2024-11-13T08:21:07Z", "2025-02-07T20:21:21Z", "2025-02-07T20:22:39Z",
                "2025-02-07T20:23:39Z", "2025-02-07T20:24:03Z", "2025-02-07T20:26:48Z",
                "2025-02-07T20:27:16Z", "2025-02-07T20:27:38Z", "2025-02-07T20:28:02Z",
                "2025-02-07T20:28:24Z"
        );

        return IntStream.range(0, signedTimes.size())
                .mapToObj(i -> Arguments.of(signedTimes.get(i), expectedContents.get(i), i));
    }

    private static Stream<String> documentsWithForbiddenPolicyUrl() {
        return Stream.of(
                "xades-signature-policy-uri-file-dev-zero.asice",
                "cades-signature-policy-uri-file-dev-zero.p7m",
                "pades-signature-policy-uri-file-dev-zero.pdf"
        );
    }

    private static Stream<String> documentsWithForbiddenAiaUrl() {
        return Stream.of(
                "xades-signature-certificate-aia-url-file-dev-zero.asice",
                "cades-signature-certificate-aia-url-file-dev-zero.p7m",
                "pades-signature-certificate-aia-url-file-dev-zero.pdf"
        );
    }

}
