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
import ee.openeid.siva.validation.document.report.Reports;
import ee.openeid.siva.validation.document.report.SimpleReport;
import ee.openeid.siva.validation.document.report.TimeStampTokenValidationData;
import ee.openeid.siva.validation.document.report.ValidationConclusion;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import ee.openeid.siva.webapp.StrictZipRestTestSupport.LogCapture;
import ee.openeid.validation.service.timestamptoken.TimeStampTokenValidationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.http.HttpResponse;
import java.util.List;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.HIDDEN_ENTRY_NAME;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.LISTED_ENTRY_NAME;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.hiddenEntryArchive;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.ASICS_MEDIA_TYPE;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.MALFORMED_DOCUMENT_RESPONSE;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.validate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(
        classes = SivaWebApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "siva.tsl.loader.load-from-cache=true"
)
class StrictZipTimestampedDataFileSpringBootTest {

    private static final String TOKEN_SIGNED_TIME = "2026-01-01T00:00:00Z";

    @Value("${local.server.port}")
    private int port;

    @MockitoBean(name = "timeStampTokenValidationService")
    private TimeStampTokenValidationService timeStampTokenValidationService;

    private LogCapture logCapture;

    @BeforeEach
    void setUp() {
        logCapture = LogCapture.start();
        when(timeStampTokenValidationService.validateDocument(any())).thenAnswer(invocation -> passedTokenReport());
    }

    @AfterEach
    void stopLogCapture() {
        logCapture.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"made-up-data-file.asice", "made-up-data-file.bdoc", "made-up-data-file.docx"})
    void refusedZipAsDataFileOfTimestampedContainerIsAnsweredAsMalformedDocument(String dataFileName) throws Exception {
        byte[] container = timestampedContainerAround(dataFileName, hiddenEntryArchive());

        HttpResponse<String> response = validate(port, "test.asics", container);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).isEqualTo(MALFORMED_DOCUMENT_RESPONSE);
        assertThat(logCapture.texts()).noneMatch(text ->
                text.contains(LISTED_ENTRY_NAME) || text.contains(HIDDEN_ENTRY_NAME) || text.contains(dataFileName));
    }

    @Test
    void textDataFileOfTimestampedContainerGetsTheTimestampReport() throws Exception {
        byte[] container = timestampedContainerAround("made-up-data-file.txt", ascii("made-up content"));

        HttpResponse<String> response = validate(port, "test.asics", container);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains("\"timeStampTokens\"")
                .contains("\"indication\":\"TOTAL-PASSED\"")
                .contains("\"signedTime\":\"" + TOKEN_SIGNED_TIME + "\"");
        assertThat(logCapture.genericServiceErrors()).containsExactly("Document format not recognized/handled");
    }

    private static byte[] timestampedContainerAround(String dataFileName, byte[] dataFile) {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii(ASICS_MEDIA_TYPE));
        zip.stored("META-INF/timestamp.tst", ascii("placeholder token"));
        zip.stored(dataFileName, dataFile);
        return zip.build();
    }

    private static Reports passedTokenReport() {
        TimeStampTokenValidationData token = new TimeStampTokenValidationData();
        token.setIndication(TimeStampTokenValidationData.Indication.TOTAL_PASSED);
        token.setSignedTime(TOKEN_SIGNED_TIME);
        ValidationConclusion validationConclusion = new ValidationConclusion();
        validationConclusion.setTimeStampTokens(List.of(token));
        validationConclusion.setSignatureForm("ASiC-S");
        validationConclusion.setValidationTime(TOKEN_SIGNED_TIME);
        return new Reports(new SimpleReport(validationConclusion), null, null);
    }

}
