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

package ee.openeid.validation.service.timestamptoken;

import ee.openeid.siva.validation.document.ValidationDocument;
import ee.openeid.siva.validation.exception.DocumentRequirementsException;
import ee.openeid.siva.validation.exception.MalformedDocumentException;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import eu.europa.esig.dss.model.DSSException;
import org.junit.jupiter.api.Test;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.REFUSAL_PREFIX;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TimeStampTokenValidationServiceStrictZipTest extends BaseTimeStampTokenValidationServiceTest {

    @Test
    void archiveBreakingAStrictRuleAndTheContainerRequirementsIsMalformed() {
        TestZipBuilder zip = containerWithTwoDataFiles();
        zip.stored("made-up-hidden-entry.txt", ascii("hidden content")).omitFromCentralDirectory();

        assertThatThrownBy(() -> validationService.validateDocument(document(zip.build())))
                .isInstanceOf(MalformedDocumentException.class)
                .cause()
                .isInstanceOf(DSSException.class)
                .hasMessageStartingWith(REFUSAL_PREFIX);
    }

    @Test
    void nonZipDocumentIsMalformed() {
        assertThatThrownBy(() -> validationService.validateDocument(document(ascii("this is not a ZIP archive"))))
                .isInstanceOf(MalformedDocumentException.class)
                .cause()
                .isInstanceOf(DSSException.class)
                .hasMessageStartingWith(REFUSAL_PREFIX);
    }

    @Test
    void acceptedContainerWithTwoDataFilesFailsTheContainerRequirements() {
        TestZipBuilder zip = containerWithTwoDataFiles();

        assertThatThrownBy(() -> validationService.validateDocument(document(zip.build())))
                .isInstanceOf(DocumentRequirementsException.class);
    }

    @Test
    void acceptedContainerWithoutTimestampFailsTheContainerRequirements() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii("application/vnd.etsi.asic-s+zip"));
        zip.stored("made-up-data-file.txt", ascii("made-up content"));

        assertThatThrownBy(() -> validationService.validateDocument(document(zip.build())))
                .isInstanceOf(DocumentRequirementsException.class);
    }

    private static TestZipBuilder containerWithTwoDataFiles() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii("application/vnd.etsi.asic-s+zip"));
        zip.stored("made-up-data-file.txt", ascii("made-up content"));
        zip.stored("other-made-up-data-file.txt", ascii("other made-up content"));
        zip.stored("META-INF/timestamp.tst", ascii("placeholder token"));
        return zip;
    }

    private static ValidationDocument document(byte[] bytes) {
        ValidationDocument validationDocument = new ValidationDocument();
        validationDocument.setName("made-up-container.asics");
        validationDocument.setBytes(bytes);
        return validationDocument;
    }

}
