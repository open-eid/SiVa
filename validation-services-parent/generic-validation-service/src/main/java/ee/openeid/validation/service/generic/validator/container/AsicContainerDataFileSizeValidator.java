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

import ee.openeid.siva.validation.security.zip.ZipStructure;
import ee.openeid.validation.service.generic.validator.report.DssSimpleReportWrapper;
import eu.europa.esig.dss.diagnostic.DiagnosticData;
import eu.europa.esig.dss.diagnostic.jaxb.XmlContainerInfo;
import eu.europa.esig.dss.simplereport.SimpleReport;
import eu.europa.esig.dss.validation.reports.Reports;
import lombok.NonNull;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static ee.openeid.validation.service.generic.validator.report.DssSimpleReportWrapper.createXmlMessage;

public class AsicContainerDataFileSizeValidator implements ContainerValidator {

    private final SimpleReport simpleReport;
    private final List<String> signatureIds;
    private final List<String> emptyDataFiles;

    public AsicContainerDataFileSizeValidator(@NonNull Reports validationReports, @NonNull ZipStructure zipStructure) {
        simpleReport = validationReports.getSimpleReport();
        signatureIds = Optional
                .ofNullable(simpleReport)
                .map(SimpleReport::getSignatureIdList)
                .orElseGet(Collections::emptyList);
        List<String> dataFiles = Optional
                .ofNullable(validationReports.getDiagnosticData())
                .map(DiagnosticData::getContainerInfo)
                .map(XmlContainerInfo::getContentFiles)
                .orElseGet(Collections::emptyList);
        emptyDataFiles = zipStructure.entries().stream()
                .filter(entry -> entry.uncompressedSize() == 0)
                .map(ZipStructure.Entry::name)
                .filter(dataFiles::contains)
                .toList();
    }

    @Override
    public void validate() {
        if (simpleReport != null) {
            emptyDataFiles.forEach(this::addEmptyDataFileWarning);
        }
    }

    private void addEmptyDataFileWarning(String dataFileName) {
        final DssSimpleReportWrapper dssSimpleReportWrapper = new DssSimpleReportWrapper(simpleReport);
        final String emptyDataFileWarning = String.format("Data file '%s' is empty", dataFileName);

        signatureIds.forEach(signatureId -> Optional
                .ofNullable(dssSimpleReportWrapper.getSignatureAdESValidationXmlDetails(signatureId))
                .ifPresent(details -> details.getWarning().add(createXmlMessage(emptyDataFileWarning)))
        );
    }

}
