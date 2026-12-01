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
import ee.openeid.siva.validation.security.DefaultZipHandlerRegistration;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import ee.openeid.siva.webapp.StrictZipRestTestSupport.LogCapture;
import eu.europa.esig.dss.asic.common.ZipUtils;
import eu.europa.esig.dss.model.DSSDocument;
import eu.europa.esig.dss.model.DSSException;
import eu.europa.esig.dss.model.InMemoryDocument;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.http.HttpResponse;
import java.util.Random;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.REFUSAL_PREFIX;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.MALFORMED_DOCUMENT_RESPONSE;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.archiveWithEntries;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.validate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        classes = SivaWebApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "siva.tsl.loader.load-from-cache=true",
                "siva.zip-container.max-allowed-entries=10",
                "siva.zip-container.archive-decompression-limit=200MB",
                "siva.zip-container.entry-decompression-limit=200MB"
        }
)
class StrictZipConfiguredLimitsSpringBootTest {

    private static final int OVER_THE_DEFAULT_DECOMPRESSION_LIMIT = 104_857_601;
    private static final String ENTRY_LIMIT_REFUSAL = REFUSAL_PREFIX + "more entries than allowed";

    @Value("${local.server.port}")
    private int port;

    private LogCapture logCapture;

    @BeforeEach
    void startLogCapture() {
        logCapture = LogCapture.start();
    }

    @AfterEach
    void stopLogCapture() {
        logCapture.close();
    }

    @AfterAll
    static void restoreDefaultRegistration() {
        DefaultZipHandlerRegistration.restore();
    }

    @Test
    void containerWithMoreEntriesThanTheConfiguredLimitIsRefusedByTheGenericService() throws Exception {
        HttpResponse<String> response = validate(port, "test.asice", archiveWithEntries(11));

        assertMalformedDocument(response);
        assertThat(logCapture.genericServiceErrors()).containsExactly(ENTRY_LIMIT_REFUSAL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"test.bdoc", "test.asics"})
    void containerWithMoreEntriesThanTheConfiguredLimitIsRefusedBeforeItReachesAValidator(String filename)
            throws Exception {
        HttpResponse<String> response = validate(port, filename, archiveWithEntries(11));

        assertMalformedDocument(response);
        assertThat(logCapture.warningsAndErrors()).isEmpty();
    }

    @Test
    void dssRefusesByTheConfiguredLimitInTheRunningApplication() {
        DSSDocument archive = new InMemoryDocument(archiveWithEntries(11), "container.asice");

        assertThatThrownBy(() -> ZipUtils.getInstance().extractEntryNames(archive))
                .isInstanceOf(DSSException.class)
                .hasMessage(ENTRY_LIMIT_REFUSAL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"test.asice", "test.asics"})
    void containerWithAsManyEntriesAsTheConfiguredLimitIsNotRefused(String filename) throws Exception {
        HttpResponse<String> response = validate(port, filename, archiveWithEntries(10));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(logCapture.genericServiceErrors()).isEmpty();
    }

    @Test
    void containerOverTheDefaultSizeLimitsIsAcceptedUnderRaisedLimits() throws Exception {
        byte[] content = contentCompressingToMoreThanAHundredth(OVER_THE_DEFAULT_DECOMPRESSION_LIMIT);
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii("application/vnd.etsi.asic-e+zip"));
        zip.deflated("made-up-large-data-file.bin", content);
        byte[] container = zip.build();
        assertThat(container.length * 100L).isGreaterThan(content.length);

        HttpResponse<String> response = validate(port, "test.asice", container);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(logCapture.genericServiceErrors()).isEmpty();
    }

    private static void assertMalformedDocument(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).isEqualTo(MALFORMED_DOCUMENT_RESPONSE);
    }

    private static byte[] contentCompressingToMoreThanAHundredth(int size) {
        Random random = new Random(1289);
        byte[] content = new byte[size];
        for (int i = 0; i < size; i++) {
            content[i] = (byte) (random.nextInt(64) == 0 ? 1 : 0);
        }
        return content;
    }

}
