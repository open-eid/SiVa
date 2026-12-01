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

import ch.qos.logback.classic.spi.ILoggingEvent;
import ee.openeid.siva.SivaWebApplication;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import ee.openeid.siva.webapp.StrictZipRestTestSupport.LogCapture;
import eu.europa.esig.dss.asic.common.ZipUtils;
import eu.europa.esig.dss.model.DSSDocument;
import eu.europa.esig.dss.model.DSSException;
import eu.europa.esig.dss.model.InMemoryDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.REFUSAL_PREFIX;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.hiddenEntryArchive;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.MALFORMED_DOCUMENT_RESPONSE;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.archiveWithEntries;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.asicsAround;
import static ee.openeid.siva.webapp.StrictZipRestTestSupport.validate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        classes = SivaWebApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "siva.tsl.loader.load-from-cache=true"
)
class StrictZipValidationSpringBootTest {

    private static final String VALIDATION_PROXY_LOGGER = "ee.openeid.siva.proxy.ValidationProxy";
    private static final String RECOGNISABLE_NAME = "recognisable-made-up-entry-name";
    private static final String OTHER_RECOGNISABLE_NAME = "other-recognisable-made-up-entry-name";
    private static final int DEFAULT_DECOMPRESSION_LIMIT = 104_857_600;
    private static final int PADDING_SIZE = 1_100_000;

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

    @ParameterizedTest
    @ValueSource(strings = {"test.asice", "test.pdf"})
    void refusedZipIsAnsweredAsMalformedDocumentByTheGenericService(String filename) throws Exception {
        HttpResponse<String> response = validate(port, filename, hiddenEntryArchive());

        assertMalformedDocument(response);
        assertThat(logCapture.genericServiceErrors()).hasSize(1).allMatch(error -> error.startsWith(REFUSAL_PREFIX));
    }

    @Test
    void refusedZipIsAnsweredAsMalformedDocumentBeforeDigiDoc4jOpensIt() throws Exception {
        HttpResponse<String> response = validate(port, "test.bdoc", hiddenEntryArchive());

        assertMalformedDocument(response);
        assertThat(logCapture.warningsAndErrors()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"test.asics", "test.scs", "test.zip"})
    void refusedZipIsAnsweredAsMalformedDocumentWhileTheRouteIsDecided(String filename) throws Exception {
        HttpResponse<String> response = validate(port, filename, hiddenEntryArchive());

        assertMalformedDocument(response);
        assertThat(logCapture.warningsAndErrors()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"test.asics", "test.scs", "test.zip"})
    void nonZipSentWithAZipContainerNameIsAnsweredAsMalformedDocument(String filename) throws Exception {
        HttpResponse<String> response = validate(port, filename, ascii("this is not a ZIP archive"));

        assertMalformedDocument(response);
    }

    @Test
    void asicsWithRefusedZipAsDataFileIsAnsweredAsMalformedDocument() throws Exception {
        byte[] container = asicsAround("made-up-nested-container.zip", hiddenEntryArchive());

        HttpResponse<String> response = validate(port, "test.asics", container);

        assertMalformedDocument(response);
    }

    @ParameterizedTest
    @ValueSource(strings = {"test.asics", "test.scs", "test.zip"})
    void asicsWithAcceptedZipAsDataFileGetsAReport(String filename) throws Exception {
        HttpResponse<String> response = validate(port, filename, acceptedContainer());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"validationConclusion\"").doesNotContain("requestErrors");
        assertThat(logCapture.warningsAndErrors()).isEmpty();
    }

    @Test
    void containerWithMoreEntriesThanTheDefaultLimitIsRefused() throws Exception {
        HttpResponse<String> response = validate(port, "test.asice", archiveWithEntries(1001));

        assertMalformedDocument(response);
        assertThat(logCapture.genericServiceErrors()).containsExactly(REFUSAL_PREFIX + "more entries than allowed");
    }

    @Test
    void containerWithAsManyEntriesAsTheDefaultLimitIsNotRefused() throws Exception {
        HttpResponse<String> response = validate(port, "test.asice", archiveWithEntries(1000));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(logCapture.genericServiceErrors()).isEmpty();
    }

    @Test
    void containerDeclaringMoreThanTheDefaultTotalSizeIsRefused() throws Exception {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("made-up-padding.bin", new byte[PADDING_SIZE]);
        zip.deflated("made-up-large-entry.bin", ascii("content"))
                .data(new byte[PADDING_SIZE])
                .uncompressedSize(DEFAULT_DECOMPRESSION_LIMIT + 1L - PADDING_SIZE);

        HttpResponse<String> response = validate(port, "test.asice", zip.build());

        assertMalformedDocument(response);
        assertThat(logCapture.genericServiceErrors())
                .containsExactly(REFUSAL_PREFIX + "declared uncompressed total size over the limit");
    }

    @Test
    void containerWithAnEntryDeclaringMoreThanTheDefaultEntrySizeIsRefused() throws Exception {
        TestZipBuilder zip = new TestZipBuilder();
        zip.deflated("made-up-large-entry.bin", ascii("content"))
                .data(new byte[PADDING_SIZE])
                .uncompressedSize(DEFAULT_DECOMPRESSION_LIMIT + 1L);

        HttpResponse<String> response = validate(port, "test.asice", zip.build());

        assertMalformedDocument(response);
        assertThat(logCapture.genericServiceErrors())
                .containsExactly(REFUSAL_PREFIX + "declared uncompressed entry size over the limit");
    }

    @Test
    void dssListsAndExtractsThroughTheStrictHandlerInTheRunningApplication() {
        DSSDocument hiddenEntryArchive = new InMemoryDocument(hiddenEntryArchive(), "container.asice");

        assertThatThrownBy(() -> ZipUtils.getInstance().extractEntryNames(hiddenEntryArchive))
                .isInstanceOf(DSSException.class)
                .hasMessageStartingWith(REFUSAL_PREFIX);
        assertThatThrownBy(() -> ZipUtils.getInstance().extractContainerContent(hiddenEntryArchive))
                .isInstanceOf(DSSException.class)
                .hasMessageStartingWith(REFUSAL_PREFIX);
    }

    @ParameterizedTest
    @ValueSource(strings = {"test.asice", "test.bdoc", "test.asics", "test.scs", "test.zip", "test.pdf"})
    void refusalRevealsNothingOfTheContainerToTheClientOrTheLog(String filename) throws Exception {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored(RECOGNISABLE_NAME, ascii("listed content"));
        zip.stored(OTHER_RECOGNISABLE_NAME, ascii("hidden content")).omitFromCentralDirectory();

        HttpResponse<String> response = validate(port, filename, zip.build());

        assertMalformedDocument(response);
        assertThat(response.headers().map().toString())
                .doesNotContain(REFUSAL_PREFIX)
                .doesNotContain(RECOGNISABLE_NAME);
        assertThat(logCapture.texts()).noneMatch(text -> text.contains(RECOGNISABLE_NAME));
        assertThat(logCapture.applicationEvents()).extracting(ILoggingEvent::getLoggerName)
                .isSubsetOf(LogCapture.GENERIC_SERVICE_LOGGER, VALIDATION_PROXY_LOGGER);
        assertThat(logCapture.warningsAndErrors()).extracting(ILoggingEvent::getLoggerName)
                .allMatch(LogCapture.GENERIC_SERVICE_LOGGER::equals);
    }

    @Test
    void concurrentRequestsGetTheAnswersOfSingleRequests() throws Exception {
        byte[] accepted = acceptedContainer();
        byte[] refused = hiddenEntryArchive();
        HttpResponse<String> singleAccepted = validate(port, "test.asics", accepted);
        assertThat(singleAccepted.statusCode()).isEqualTo(200);
        ExecutorService executor = Executors.newFixedThreadPool(8);

        try {
            List<Future<HttpResponse<String>>> acceptedAnswers = new ArrayList<>();
            List<Future<HttpResponse<String>>> refusedAnswers = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                acceptedAnswers.add(executor.submit(request("test.asics", accepted)));
                refusedAnswers.add(executor.submit(request("test.asics", refused)));
            }

            for (Future<HttpResponse<String>> answer : acceptedAnswers) {
                HttpResponse<String> response = answer.get(60, TimeUnit.SECONDS);
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(withoutValidationTime(response.body()))
                        .isEqualTo(withoutValidationTime(singleAccepted.body()));
            }
            for (Future<HttpResponse<String>> answer : refusedAnswers) {
                assertMalformedDocument(answer.get(60, TimeUnit.SECONDS));
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private Callable<HttpResponse<String>> request(String filename, byte[] document) {
        return () -> validate(port, filename, document);
    }

    private static byte[] acceptedContainer() {
        TestZipBuilder nested = new TestZipBuilder();
        nested.stored("made-up-nested-entry.txt", ascii("nested content"));
        return asicsAround("made-up-nested-container.zip", nested.build());
    }

    private static void assertMalformedDocument(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).isEqualTo(MALFORMED_DOCUMENT_RESPONSE);
    }

    private static String withoutValidationTime(String report) {
        return report.replaceAll("\"validationTime\":\"[^\"]*\"", "");
    }

}
