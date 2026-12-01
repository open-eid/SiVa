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

package ee.openeid.validation.service.timemark;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import ee.openeid.siva.validation.configuration.ReportConfigurationProperties;
import ee.openeid.siva.validation.configuration.ZipContainerLimitProperties;
import ee.openeid.siva.validation.document.ValidationDocument;
import ee.openeid.siva.validation.exception.MalformedDocumentException;
import ee.openeid.siva.validation.security.StrictZipContainerHandler;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import ee.openeid.siva.validation.service.signature.policy.properties.ConstraintDefinedPolicy;
import ee.openeid.siva.validation.util.ByteSequence;
import ee.openeid.validation.service.timemark.report.TimemarkContainerValidationReportBuilder;
import ee.openeid.validation.service.timemark.signature.policy.BDOCConfigurationService;
import ee.openeid.validation.service.timemark.signature.policy.PolicyConfigurationWrapper;
import eu.europa.esig.dss.model.DSSException;
import org.digidoc4j.Configuration;
import org.digidoc4j.ContainerBuilder;
import org.digidoc4j.exceptions.DigiDoc4JException;
import org.digidoc4j.impl.asic.asice.bdoc.BDocContainer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.REFUSAL_PREFIX;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TimemarkContainerValidationServiceStrictZipTest {

    @Mock
    private BDOCConfigurationService bdocConfigurationService;

    @Mock
    private ReportConfigurationProperties reportConfigurationProperties;

    @Mock
    private PolicyConfigurationWrapper policyConfigurationWrapper;

    @Mock
    private ConstraintDefinedPolicy constraintDefinedPolicy;

    @Mock
    private TimemarkContainerValidationReportBuilderFactory reportBuilderFactory;

    @Mock
    private TimemarkContainerValidationReportBuilder reportBuilder;

    @Mock
    private ContainerBuilder containerBuilder;

    @Mock
    private BDocContainer container;

    private final StrictZipContainerHandler handler =
            Mockito.spy(new StrictZipContainerHandler(new ZipContainerLimitProperties()));

    private TimemarkContainerValidationService service;

    @BeforeEach
    void setUp() {
        when(bdocConfigurationService.loadPolicyConfiguration(any())).thenReturn(policyConfigurationWrapper);
        service = new TimemarkContainerValidationService();
        service.setBdocConfigurationService(bdocConfigurationService);
        service.setReportConfigurationProperties(reportConfigurationProperties);
        service.setTimemarkContainerValidationReportBuilderFactory(reportBuilderFactory);
        service.setStrictZipContainerHandler(handler);
    }

    @Test
    void refusedZipIsMalformedBeforeDigiDoc4jIsReached() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("made-up-listed-entry.txt", ascii("listed content"));
        zip.stored("made-up-hidden-entry.txt", ascii("hidden content")).omitFromCentralDirectory();
        ValidationDocument document = document("made-up-container.bdoc", zip.build());

        try (MockedStatic<ContainerBuilder> mockedStaticContainerBuilder = Mockito.mockStatic(ContainerBuilder.class)) {
            assertThatThrownBy(() -> service.validateDocument(document))
                    .isInstanceOf(MalformedDocumentException.class)
                    .cause()
                    .isInstanceOf(DSSException.class)
                    .hasMessageStartingWith(REFUSAL_PREFIX);

            mockedStaticContainerBuilder.verifyNoInteractions();
        }
        verifyNoInteractions(reportBuilderFactory);
    }

    @Test
    void acceptedZipIsScannedOnceBeforeTheContainerIsCreated() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii("application/vnd.etsi.asic-e+zip"));
        zip.stored("made-up-data-file.txt", ascii("made-up content"));
        ValidationDocument document = document("made-up-container.bdoc", zip.build());

        validateWithMockedContainerCreation(document);

        InOrder inOrder = inOrder(handler, containerBuilder);
        inOrder.verify(handler).scanArchive(any(ByteSequence.class));
        inOrder.verify(containerBuilder).fromStream(any());
        inOrder.verify(containerBuilder).build();
    }

    @Test
    void ddocIsHandedToDigiDoc4jWithoutAScan() {
        ValidationDocument document = document("made-up-container.ddoc", ascii("<SignedDoc/>"));

        validateWithMockedContainerCreation(document);

        verify(handler, never()).scanArchive(any(ByteSequence.class));
        verify(containerBuilder).build();
    }

    @Test
    void documentStartingWithPkButNotTheZipSignatureIsHandedToDigiDoc4jWithoutAScan() {
        ValidationDocument document = document("made-up-container.bdoc", ascii("PK made-up bytes that are no ZIP"));

        validateWithMockedContainerCreation(document);

        verify(handler, never()).scanArchive(any(ByteSequence.class));
        verify(containerBuilder).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PK made-up bytes that are no ZIP", "PK\u0003"})
    void documentWithoutTheZipSignatureIsAnsweredByDigiDoc4jWithoutAScan(String content) {
        Logger serviceLogger = (Logger) LoggerFactory.getLogger(TimemarkContainerValidationService.class);
        Logger digiDoc4jLogger = (Logger) LoggerFactory.getLogger("org.digidoc4j");
        ListAppender<ILoggingEvent> serviceLog = new ListAppender<>();
        ListAppender<ILoggingEvent> digiDoc4jLog = new ListAppender<>();
        capture(serviceLogger, serviceLog);
        capture(digiDoc4jLogger, digiDoc4jLog);
        when(policyConfigurationWrapper.getConfiguration()).thenReturn(Configuration.of(Configuration.Mode.TEST));
        ValidationDocument document = document("made-up-container.bdoc", ascii(content));

        try {
            assertThatThrownBy(() -> service.validateDocument(document))
                    .isInstanceOf(MalformedDocumentException.class)
                    .cause()
                    .isInstanceOf(DigiDoc4JException.class);
        } finally {
            release(serviceLogger, serviceLog);
            release(digiDoc4jLogger, digiDoc4jLog);
        }

        verify(handler, never()).scanArchive(any(ByteSequence.class));
        assertThat(serviceLog.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo("Unable to create container from validation document");
        });
        assertThat(digiDoc4jLog.list).isNotEmpty();
    }

    private static void capture(Logger logger, ListAppender<ILoggingEvent> appender) {
        appender.start();
        logger.addAppender(appender);
        logger.setAdditive(false);
    }

    private static void release(Logger logger, ListAppender<ILoggingEvent> appender) {
        logger.setAdditive(true);
        logger.detachAppender(appender);
        appender.stop();
    }

    private void validateWithMockedContainerCreation(ValidationDocument document) {
        when(policyConfigurationWrapper.getPolicy()).thenReturn(constraintDefinedPolicy);
        when(reportBuilderFactory.getReportBuilder(any(), any(), any(), any(), anyBoolean())).thenReturn(reportBuilder);

        try (MockedStatic<ContainerBuilder> mockedStaticContainerBuilder = Mockito.mockStatic(ContainerBuilder.class)) {
            mockContainerCreation(mockedStaticContainerBuilder);

            service.validateDocument(document);
        }
    }

    private void mockContainerCreation(MockedStatic<ContainerBuilder> mockedStaticContainerBuilder) {
        mockedStaticContainerBuilder.when(ContainerBuilder::aContainer).thenReturn(containerBuilder);
        when(containerBuilder.fromStream(any())).thenReturn(containerBuilder);
        when(containerBuilder.withConfiguration(any())).thenReturn(containerBuilder);
        when(containerBuilder.build()).thenReturn(container);
    }

    private static ValidationDocument document(String name, byte[] bytes) {
        ValidationDocument validationDocument = new ValidationDocument();
        validationDocument.setName(name);
        validationDocument.setBytes(bytes);
        return validationDocument;
    }

}
