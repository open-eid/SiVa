/*
 * Copyright 2016 - 2026 Riigi Infosüsteemi Amet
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

import com.google.common.io.BaseEncoding;
import ee.openeid.siva.validation.configuration.ReportConfigurationProperties;
import ee.openeid.siva.validation.document.ValidationDocument;
import ee.openeid.siva.validation.document.report.Reports;
import ee.openeid.siva.validation.exception.MalformedDocumentException;
import ee.openeid.siva.validation.exception.ValidationServiceException;
import ee.openeid.siva.validation.service.ValidationService;
import ee.openeid.siva.validation.service.signature.policy.ConstraintLoadingSignaturePolicyService;
import ee.openeid.siva.validation.service.signature.policy.InvalidPolicyException;
import ee.openeid.siva.validation.service.signature.policy.properties.ConstraintDefinedPolicy;
import ee.openeid.siva.validation.validator.AIASourceFactory;
import ee.openeid.siva.validation.validator.SignaturePolicyProviderFactory;
import ee.openeid.tsl.configuration.AlwaysFailingCRLSource;
import ee.openeid.validation.service.generic.validator.RevocationFreshnessValidator;
import ee.openeid.validation.service.generic.validator.container.ContainerValidatorFactory;
import ee.openeid.validation.service.generic.validator.ocsp.OCSPSourceFactory;
import ee.openeid.validation.service.generic.validator.report.GenericValidationReportBuilder;
import ee.openeid.validation.service.generic.validator.report.ReportBuilderData;
import eu.europa.esig.dss.enumerations.MimeType;
import eu.europa.esig.dss.enumerations.TokenExtractionStrategy;
import eu.europa.esig.dss.enumerations.ValidationLevel;
import eu.europa.esig.dss.model.DSSDocument;
import eu.europa.esig.dss.model.DSSException;
import eu.europa.esig.dss.model.InMemoryDocument;
import eu.europa.esig.dss.spi.exception.IllegalInputException;
import eu.europa.esig.dss.spi.policy.SignaturePolicyProvider;
import eu.europa.esig.dss.spi.x509.aia.AIASource;
import eu.europa.esig.dss.spi.tsl.TrustedListsCertificateSource;
import eu.europa.esig.dss.spi.validation.CommonCertificateVerifier;
import eu.europa.esig.dss.validation.SignedDocumentValidator;
import org.apache.commons.lang3.StringUtils;
import org.digidoc4j.impl.asic.xades.XadesValidationReportProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static ee.openeid.validation.service.generic.GenericValidationConstants.GENERIC_POLICY_SERVICE_BEAN_NAME;
import static ee.openeid.validation.service.generic.GenericValidationConstants.GENERIC_TRUSTED_LISTS_CERTIFICATE_SOURCE_BEAN_NAME;

@Service
public class GenericValidationService implements ValidationService {

    private static final Logger LOGGER = LoggerFactory.getLogger(GenericValidationService.class);
    private static final ValidationLevel DEFAULT_VALIDATION_LEVEL = ValidationLevel.ARCHIVAL_DATA;

    private TrustedListsCertificateSource trustedListsCertificateSource;
    private ConstraintLoadingSignaturePolicyService signaturePolicyService;
    private ReportConfigurationProperties reportConfigurationProperties;
    private AIASourceFactory aiaSourceFactory;
    private SignaturePolicyProviderFactory signaturePolicyProviderFactory;
    private ContainerValidatorFactory containerValidatorFactory;
    private OCSPSourceFactory ocspSourceFactory;

    @Override
    public Reports validateDocument(ValidationDocument validationDocument) throws DSSException {
        return validateDocuments(Collections.singletonList(validationDocument)).get(0);
    }

    /**
     * Validates the documents of one validation request, each one separately. They share one AIA
     * source and one signature policy provider, so that the limits of downloads per validation apply
     * to the request and not to each of its documents.
     */
    protected List<Reports> validateDocuments(List<ValidationDocument> validationDocuments) {
        AIASource aiaSource;
        SignaturePolicyProvider signaturePolicyProvider;
        try {
            aiaSource = aiaSourceFactory.create();
            signaturePolicyProvider = signaturePolicyProviderFactory.create();
        } catch (RuntimeException e) {
            // Handled as before they were shared, when they were created in the validation of each document
            endExceptionally(e);
            throw new ValidationServiceException(getClass().getSimpleName(), e);
        }
        return validationDocuments.stream()
                .map(validationDocument -> validateDocument(validationDocument, aiaSource, signaturePolicyProvider))
                .collect(Collectors.toList());
    }

    private Reports validateDocument(ValidationDocument validationDocument, AIASource aiaSource,
                                     SignaturePolicyProvider signaturePolicyProvider) {
        try {
            if (LOGGER.isInfoEnabled()) {
                LOGGER.info("WsValidateDocument: begin");
            }

            if (validationDocument == null) {
                throw new ValidationServiceException(getClass().getSimpleName(), new Exception("No request document found"));
            }
            SignedDocumentValidator validator = createValidatorFromDocument(validationDocument, aiaSource, signaturePolicyProvider);

            final ConstraintDefinedPolicy policy = signaturePolicyService.getPolicy(validationDocument.getSignaturePolicy());

            final eu.europa.esig.dss.validation.reports.Reports reports = validator.validateDocument(policy.getConstraintDataStream());
            XadesValidationReportProcessor.process(reports);

            new RevocationFreshnessValidator(reports).validate();
            containerValidatorFactory.create(reports, validationDocument).validate();

            if (LOGGER.isInfoEnabled()) {
                LOGGER.info(
                        "Validation completed. Total signature count: {} and valid signature count: {}",
                        reports.getSimpleReport().getSignaturesCount(),
                        reports.getSimpleReport().getValidSignaturesCount()
                );

                LOGGER.info("WsValidateDocument: end");
            }
            ReportBuilderData reportBuilderData = ReportBuilderData.builder()
                    .dssReports(reports)
                    .validationLevel(getValidationLevel(validationDocument))
                    .validationDocument(validationDocument)
                    .policy(policy)
                    .isReportSignatureEnabled(reportConfigurationProperties.isReportSignatureEnabled())
                    .build();

            return new GenericValidationReportBuilder(reportBuilderData).build();
        } catch (InvalidPolicyException e) {
            endExceptionally(e);
            throw e;
        } catch (MalformedDocumentException | DSSException | IllegalInputException e) {
            endExceptionally(e);
            throw constructMalformedDocumentException(e);
        } catch (Exception e) {

            endExceptionally(e);
            if (e.getCause() instanceof BaseEncoding.DecodingException) {
                throw constructMalformedDocumentException(e);
            }
            throw new ValidationServiceException(getClass().getSimpleName(), e);
        }
    }

    protected SignedDocumentValidator createValidatorFromDocument(final ValidationDocument validationDocument, AIASource aiaSource,
                                                                  SignaturePolicyProvider signaturePolicyProvider) {
        final DSSDocument dssDocument = createDssDocument(validationDocument);
        SignedDocumentValidator validator = createSignedDocumentValidator(dssDocument);
        CommonCertificateVerifier certificateVerifier = createCertificateVerifier(aiaSource);

        LOGGER.debug("Certificate pool size: {}", getCertificatePoolSize(certificateVerifier));
        validator.setCertificateVerifier(certificateVerifier);
        validator.setSignaturePolicyProvider(signaturePolicyProvider);
        validator.setValidationLevel(getValidationLevel(validationDocument));
        Optional.ofNullable(validationDocument.getValidationTime()).ifPresent(validator::setValidationTime);

        validator.setTokenExtractionStrategy(TokenExtractionStrategy.EXTRACT_CERTIFICATES_AND_TIMESTAMPS_AND_REVOCATION_DATA);
        return validator;
    }

    protected DSSDocument createDssDocument(final ValidationDocument validationDocument) {
        if (validationDocument == null) {
            return null;
        }
        final InMemoryDocument dssDocument = new InMemoryDocument(validationDocument.getBytes());
        dssDocument.setName(validationDocument.getName());
        dssDocument.setMimeType(MimeType.fromFileName(validationDocument.getName()));

        return dssDocument;
    }

    private SignedDocumentValidator createSignedDocumentValidator(DSSDocument dssDocument) {
        try {
            return SignedDocumentValidator.fromDocument(dssDocument);
        } catch (UnsupportedOperationException e) {
            // Some of the validation proxies make decisions based on that specific exception message
            // TODO: find a better mechanism for communicating to the validation proxies
            //  when such a document format is not supported by DSS
            throw new IllegalInputException(e.getMessage(), e);
        }
    }

    private CommonCertificateVerifier createCertificateVerifier(AIASource aiaSource) {
        CommonCertificateVerifier certificateVerifier = new CommonCertificateVerifier(true);
        certificateVerifier.setTrustedCertSources(trustedListsCertificateSource);
        certificateVerifier.setOcspSource(ocspSourceFactory.create());
        certificateVerifier.setCrlSource(new AlwaysFailingCRLSource());
        certificateVerifier.setAIASource(aiaSource);
        return certificateVerifier;
    }

    private static ValidationLevel getValidationLevel(ValidationDocument validationDocument) {
        return Optional
                .ofNullable(validationDocument.getValidationLevel())
                .filter(StringUtils::isNotBlank)
                .map(ValidationLevel::valueOf)
                .orElse(DEFAULT_VALIDATION_LEVEL);
    }

    private int getCertificatePoolSize(CommonCertificateVerifier certificateVerifier) {
        return certificateVerifier.getTrustedCertSources().getNumberOfCertificates();
    }

    protected RuntimeException constructMalformedDocumentException(Exception cause) {
        return new MalformedDocumentException(cause);
    }

    private void endExceptionally(Exception e) {
        LOGGER.error(e.getMessage(), e);
        LOGGER.info("WsValidateDocument: end with exception");
    }

    @Autowired
    @Qualifier(value = GENERIC_POLICY_SERVICE_BEAN_NAME)
    public void setSignaturePolicyService(ConstraintLoadingSignaturePolicyService signaturePolicyService) {
        this.signaturePolicyService = signaturePolicyService;
    }

    @Autowired
    @Qualifier(value = GENERIC_TRUSTED_LISTS_CERTIFICATE_SOURCE_BEAN_NAME)
    public void setTrustedListsCertificateSource(TrustedListsCertificateSource trustedListsCertificateSource) {
        this.trustedListsCertificateSource = trustedListsCertificateSource;
    }

    @Autowired
    public void setReportConfigurationProperties(ReportConfigurationProperties reportConfigurationProperties) {
        this.reportConfigurationProperties = reportConfigurationProperties;
    }

    @Autowired
    public void setContainerValidatorFactory(ContainerValidatorFactory containerValidatorFactory) {
        this.containerValidatorFactory = containerValidatorFactory;
    }

    @Autowired
    public void setOcspSourceFactory(OCSPSourceFactory ocspSourceFactory) {
        this.ocspSourceFactory = ocspSourceFactory;
    }

    @Autowired
    public void setAiaSourceFactory(AIASourceFactory aiaSourceFactory) {
        this.aiaSourceFactory = aiaSourceFactory;
    }

    @Autowired
    public void setSignaturePolicyProviderFactory(SignaturePolicyProviderFactory signaturePolicyProviderFactory) {
        this.signaturePolicyProviderFactory = signaturePolicyProviderFactory;
    }
}
