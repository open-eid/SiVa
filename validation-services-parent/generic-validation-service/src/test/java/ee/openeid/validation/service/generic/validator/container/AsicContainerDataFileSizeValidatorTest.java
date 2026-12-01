/*
 * Copyright 2021 - 2026 Riigi Infosüsteemi Amet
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

package ee.openeid.validation.service.generic.validator.container;

import ee.openeid.siva.validation.configuration.ZipContainerLimitProperties;
import ee.openeid.siva.validation.security.StrictZipContainerHandler;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import ee.openeid.siva.validation.security.zip.ZipStructure;
import ee.openeid.siva.validation.util.ArrayByteSequence;
import ee.openeid.validation.service.generic.helper.TestXmlDetailUtils;
import eu.europa.esig.dss.diagnostic.jaxb.XmlContainerInfo;
import eu.europa.esig.dss.diagnostic.jaxb.XmlDiagnosticData;
import eu.europa.esig.dss.simplereport.jaxb.XmlDetails;
import eu.europa.esig.dss.simplereport.jaxb.XmlMessage;
import eu.europa.esig.dss.simplereport.jaxb.XmlSignature;
import eu.europa.esig.dss.simplereport.jaxb.XmlSimpleReport;
import eu.europa.esig.dss.validation.reports.Reports;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class AsicContainerDataFileSizeValidatorTest {

    private static final StrictZipContainerHandler HANDLER =
            new StrictZipContainerHandler(new ZipContainerLimitProperties());

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 5})
    void emptyDataFilesAreWarnedAboutOnEverySignatureInStoredOrder(int signatureCount) {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii("application/vnd.etsi.asic-e+zip"));
        zip.stored("data-file-1", ascii("content"));
        zip.stored("empty-data-file-2", new byte[0]);
        zip.deflated("data-file-3", ascii("other content, other content, other content"));
        zip.deflated("empty-data-file-4", new byte[0]);
        zip.stored("META-INF/empty-entry-that-is-no-data-file", new byte[0]);
        Map<String, List<XmlMessage>> warningsBySignatureId = new LinkedHashMap<>();
        for (int i = 0; i < signatureCount; ++i) {
            warningsBySignatureId.put("signature-with-id-" + i, new ArrayList<>());
        }
        List<String> dataFiles = List.of("empty-data-file-4", "data-file-3", "empty-data-file-2", "data-file-1");

        createValidatorFor(dataFiles, warningsBySignatureId, zip).validate();

        for (List<XmlMessage> signatureWarnings : warningsBySignatureId.values()) {
            TestXmlDetailUtils.assertEquals(
                    TestXmlDetailUtils.createMessageListWithNullKeys(
                            "Data file 'empty-data-file-2' is empty",
                            "Data file 'empty-data-file-4' is empty"
                    ),
                    signatureWarnings
            );
        }
    }

    @Test
    void emptyDataFilesAreWarnedAboutInStoredOrderWhenTheCentralDirectoryListsThemDifferently() {
        TestZipBuilder zip = new TestZipBuilder();
        TestZipBuilder.Entry first = zip.stored("empty-data-file-1", new byte[0]);
        TestZipBuilder.Entry second = zip.stored("empty-data-file-2", new byte[0]);
        zip.centralOrder(second, first);
        List<XmlMessage> signatureWarnings = new ArrayList<>();

        createValidatorFor(
                List.of("empty-data-file-1", "empty-data-file-2"), Map.of("signature-with-id-0", signatureWarnings), zip
        ).validate();

        TestXmlDetailUtils.assertEquals(
                TestXmlDetailUtils.createMessageListWithNullKeys(
                        "Data file 'empty-data-file-1' is empty",
                        "Data file 'empty-data-file-2' is empty"
                ),
                signatureWarnings
        );
    }

    @Test
    void reportWithoutSignaturesIsLeftUntouched() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("empty-data-file", new byte[0]);
        AsicContainerDataFileSizeValidator validator = createValidatorFor(List.of("empty-data-file"), Map.of(), zip);

        assertDoesNotThrow(validator::validate);
    }

    @Test
    void containerWithoutEmptyDataFileAddsNoWarning() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("data-file-1", ascii("content"));
        zip.stored("empty-entry-that-is-no-data-file", new byte[0]);
        Map<String, List<XmlMessage>> warningsBySignatureId = new LinkedHashMap<>();
        warningsBySignatureId.put("signature-with-id-0", new ArrayList<>());
        warningsBySignatureId.put("signature-with-id-1", new ArrayList<>());

        createValidatorFor(List.of("data-file-1"), warningsBySignatureId, zip).validate();

        for (List<XmlMessage> signatureWarnings : warningsBySignatureId.values()) {
            TestXmlDetailUtils.assertEquals(List.of(), signatureWarnings);
        }
    }

    @Test
    void warningOfEmptyDataFileIsAppendedToExistingWarnings() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("data-file", new byte[0]);
        List<XmlMessage> signatureWarnings = TestXmlDetailUtils.createMessageList(
                TestXmlDetailUtils.createMessage("Key 1", "Existing warning 1"),
                TestXmlDetailUtils.createMessage("Key 2", "Existing warning 2")
        );

        createValidatorFor(List.of("data-file"), Map.of("123", signatureWarnings), zip).validate();

        TestXmlDetailUtils.assertEquals(
                TestXmlDetailUtils.createMessageList(
                        TestXmlDetailUtils.createMessage("Key 1", "Existing warning 1"),
                        TestXmlDetailUtils.createMessage("Key 2", "Existing warning 2"),
                        TestXmlDetailUtils.createMessage(null, "Data file 'data-file' is empty")
                ),
                signatureWarnings
        );
    }

    private static AsicContainerDataFileSizeValidator createValidatorFor(
            List<String> dataFilesNames, Map<String, List<XmlMessage>> mappingsOfSignatureIdToWarningList, TestZipBuilder zip
    ) {
        XmlDiagnosticData diagnosticData = new XmlDiagnosticData();
        XmlContainerInfo containerInfo = new XmlContainerInfo();
        containerInfo.getContentFiles().addAll(dataFilesNames);
        diagnosticData.setContainerInfo(containerInfo);

        final XmlSimpleReport simpleReport = new XmlSimpleReport();
        mappingsOfSignatureIdToWarningList.forEach((signatureId, signatureWarningList) -> {
            XmlSignature simpleReportSignature = Mockito.mock(XmlSignature.class);
            Mockito.doReturn(signatureId).when(simpleReportSignature).getId();
            simpleReport.getSignatureOrTimestampOrEvidenceRecord().add(simpleReportSignature);

            XmlDetails signatureAdESValidationDetails = Mockito.mock(XmlDetails.class);
            Mockito.doReturn(signatureWarningList).when(signatureAdESValidationDetails).getWarning();
            Mockito.doReturn(signatureAdESValidationDetails).when(simpleReportSignature).getAdESValidationDetails();
        });

        Reports validationReports = new Reports(diagnosticData, null, simpleReport, null);
        ZipStructure zipStructure = HANDLER.scanArchive(new ArrayByteSequence(zip.build()));
        return new AsicContainerDataFileSizeValidator(validationReports, zipStructure);
    }

}
