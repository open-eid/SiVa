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

package ee.openeid.validation.service.generic;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import ee.openeid.siva.validation.document.ValidationDocument;
import ee.openeid.siva.validation.document.report.Reports;
import ee.openeid.siva.validation.configuration.ZipContainerLimitProperties;
import ee.openeid.siva.validation.exception.MalformedDocumentException;
import ee.openeid.siva.validation.security.DefaultZipHandlerRegistration;
import ee.openeid.siva.validation.security.StrictZipContainerHandler;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import eu.europa.esig.dss.asic.common.ZipUtils;
import eu.europa.esig.dss.model.DSSException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Date;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.REFUSAL_PREFIX;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.hiddenEntryArchive;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verifyNoInteractions;

class GenericValidationServiceStrictZipTest extends GenericValidationServiceTestBase {

    private static final Date VALIDATION_TIME = Date.from(Instant.parse("2026-01-01T00:00:00Z"));

    private final Logger serviceLogger = (Logger) LoggerFactory.getLogger(GenericValidationService.class);
    private final ListAppender<ILoggingEvent> logAppender = new ListAppender<>();

    @BeforeEach
    void captureServiceLog() {
        logAppender.start();
        serviceLogger.addAppender(logAppender);
        serviceLogger.setAdditive(false);
    }

    @AfterEach
    void releaseServiceLog() {
        serviceLogger.setAdditive(true);
        serviceLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    @Test
    void refusedZipIsMalformedAndTheRefusalIsLoggedOnce() {
        ValidationDocument document = document("made-up-container.asice", hiddenEntryArchive());

        assertThatThrownBy(() -> validationService.validateDocument(document))
                .isInstanceOf(MalformedDocumentException.class)
                .cause()
                .isInstanceOf(DSSException.class)
                .hasMessageStartingWith(REFUSAL_PREFIX);

        assertRefusalLoggedOnce();
    }

    @Test
    void asicsWithRefusedZipAsDataFileIsMalformed() {
        ValidationDocument document = document("made-up-container.asics", asicsAround(hiddenEntryArchive()));

        assertThatThrownBy(() -> validationService.validateDocument(document))
                .isInstanceOf(MalformedDocumentException.class)
                .cause()
                .isInstanceOf(DSSException.class)
                .hasMessageStartingWith(REFUSAL_PREFIX);

        assertRefusalLoggedOnce();
    }

    @Test
    void asicsWithAcceptedZipAsDataFileGivesAReportWithoutSignatures() {
        TestZipBuilder nested = new TestZipBuilder();
        nested.stored("made-up-nested-entry.txt", ascii("nested content"));
        ValidationDocument document = document("made-up-container.asics", asicsAround(nested.build()));

        Reports reports = validationService.validateDocument(document);

        assertThat(reports.getSimpleReport().getValidationConclusion().getSignaturesCount()).isZero();
        assertThat(logAppender.list).extracting(ILoggingEvent::getLevel).doesNotContain(Level.ERROR, Level.WARN);
    }

    @ParameterizedTest
    @CsvSource({
            "made-up-document.pdf, %PDF-1.7 made-up content that is no PDF",
            "made-up-signature.xml, <made-up-root>no signature</made-up-root>"
    })
    void documentThatIsNoZipNeverReachesTheStrictHandler(String name, String content) {
        StrictZipContainerHandler handler = Mockito.spy(new StrictZipContainerHandler(new ZipContainerLimitProperties()));
        ZipUtils.getInstance().setZipContainerHandlerBuilder(() -> handler);

        try {
            catchThrowable(() -> validationService.validateDocument(document(name, ascii(content))));
        } finally {
            DefaultZipHandlerRegistration.restore();
        }

        verifyNoInteractions(handler);
    }

    private void assertRefusalLoggedOnce() {
        assertThat(logAppender.list)
                .filteredOn(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                    assertThat(event.getFormattedMessage()).startsWith(REFUSAL_PREFIX);
                });
    }

    private static byte[] asicsAround(byte[] dataFile) {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii("application/vnd.etsi.asic-s+zip"));
        zip.stored("made-up-nested-container.zip", dataFile);
        return zip.build();
    }

    private static ValidationDocument document(String name, byte[] bytes) {
        ValidationDocument validationDocument = new ValidationDocument();
        validationDocument.setName(name);
        validationDocument.setBytes(bytes);
        validationDocument.setValidationTime(VALIDATION_TIME);
        return validationDocument;
    }

}
