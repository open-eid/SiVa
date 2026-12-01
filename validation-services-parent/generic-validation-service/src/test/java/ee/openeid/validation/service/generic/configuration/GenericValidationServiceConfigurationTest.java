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

package ee.openeid.validation.service.generic.configuration;

import ee.openeid.siva.validation.configuration.ZipContainerLimitProperties;
import ee.openeid.siva.validation.document.ValidationDocument;
import ee.openeid.siva.validation.security.StrictZipContainerHandler;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import ee.openeid.validation.service.generic.helper.TestXmlDetailUtils;
import ee.openeid.validation.service.generic.validator.container.ContainerValidator;
import ee.openeid.validation.service.generic.validator.container.ContainerValidatorFactory;
import eu.europa.esig.dss.diagnostic.jaxb.XmlContainerInfo;
import eu.europa.esig.dss.diagnostic.jaxb.XmlDiagnosticData;
import eu.europa.esig.dss.enumerations.ASiCContainerType;
import eu.europa.esig.dss.simplereport.jaxb.XmlDetails;
import eu.europa.esig.dss.simplereport.jaxb.XmlMessage;
import eu.europa.esig.dss.simplereport.jaxb.XmlSignature;
import eu.europa.esig.dss.simplereport.jaxb.XmlSimpleReport;
import eu.europa.esig.dss.validation.reports.Reports;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static org.junit.jupiter.api.Assertions.assertSame;

class GenericValidationServiceConfigurationTest {

    private final ContainerValidatorFactory containerValidatorFactory = new GenericValidationServiceConfiguration()
            .containerValidatorFactory(new StrictZipContainerHandler(new ZipContainerLimitProperties()));

    @Test
    void emptyDataFileOfAsicContainerIsWarnedAboutOnEverySignature() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii("application/vnd.etsi.asic-e+zip"));
        zip.deflated("data-file", ascii("content, content, content"));
        zip.stored("empty-data-file", new byte[0]);
        zip.stored("META-INF/empty-entry-that-is-no-data-file", new byte[0]);
        List<XmlMessage> firstSignatureWarnings = new ArrayList<>();
        List<XmlMessage> secondSignatureWarnings = new ArrayList<>();
        XmlSimpleReport simpleReport = new XmlSimpleReport();
        addSignature(simpleReport, "signature-1", firstSignatureWarnings);
        addSignature(simpleReport, "signature-2", secondSignatureWarnings);
        Reports reports = new Reports(
                asicDiagnosticData(List.of("data-file", "empty-data-file")), null, simpleReport, null
        );

        containerValidatorFactory.create(reports, validationDocument(zip.build())).validate();

        List<XmlMessage> expectedWarnings =
                TestXmlDetailUtils.createMessageListWithNullKeys("Data file 'empty-data-file' is empty");
        TestXmlDetailUtils.assertEquals(expectedWarnings, firstSignatureWarnings);
        TestXmlDetailUtils.assertEquals(expectedWarnings, secondSignatureWarnings);
    }

    @Test
    void documentThatIsNoAsicContainerIsNotScanned() {
        Reports reports = new Reports(new XmlDiagnosticData(), null, new XmlSimpleReport(), null);

        ContainerValidator containerValidator =
                containerValidatorFactory.create(reports, validationDocument(ascii("not a ZIP archive")));

        assertSame(ContainerValidator.NO_OP_INSTANCE, containerValidator);
    }

    private static XmlDiagnosticData asicDiagnosticData(List<String> contentFiles) {
        XmlContainerInfo containerInfo = new XmlContainerInfo();
        containerInfo.setContainerType(ASiCContainerType.ASiC_E);
        containerInfo.getContentFiles().addAll(contentFiles);
        XmlDiagnosticData diagnosticData = new XmlDiagnosticData();
        diagnosticData.setContainerInfo(containerInfo);
        return diagnosticData;
    }

    private static void addSignature(XmlSimpleReport simpleReport, String signatureId, List<XmlMessage> warnings) {
        XmlSignature signature = Mockito.mock(XmlSignature.class);
        XmlDetails adesValidationDetails = Mockito.mock(XmlDetails.class);
        Mockito.doReturn(signatureId).when(signature).getId();
        Mockito.doReturn(adesValidationDetails).when(signature).getAdESValidationDetails();
        Mockito.doReturn(warnings).when(adesValidationDetails).getWarning();
        simpleReport.getSignatureOrTimestampOrEvidenceRecord().add(signature);
    }

    private static ValidationDocument validationDocument(byte[] bytes) {
        ValidationDocument validationDocument = new ValidationDocument();
        validationDocument.setBytes(bytes);
        return validationDocument;
    }

}
