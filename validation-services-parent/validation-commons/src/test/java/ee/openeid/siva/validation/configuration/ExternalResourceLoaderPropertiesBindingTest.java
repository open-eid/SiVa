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

package ee.openeid.siva.validation.configuration;

import ee.openeid.siva.validation.helper.TestLog;
import eu.europa.esig.dss.spi.client.http.Protocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;

class ExternalResourceLoaderPropertiesBindingTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfiguration.class);

    @Test
    void context_WhenNothingIsConfigured_UsesDefaults() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            AIALoaderProperties aia = context.getBean(AIALoaderProperties.class);
            SignaturePolicyDocumentLoaderProperties policy = context.getBean(SignaturePolicyDocumentLoaderProperties.class);

            assertThat(aia.getAcceptedProtocols()).containsExactly(Protocol.HTTP, Protocol.HTTPS);
            assertThat(aia.getConnectTimeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(aia.getReadTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(aia.getMaxResponseSize()).isEqualTo(DataSize.ofMegabytes(1));
            assertThat(aia.getMaxDownloadDuration()).isEqualTo(Duration.ofSeconds(15));
            assertThat(aia.getMaxDownloadDurationPerValidation()).isEqualTo(Duration.ofSeconds(30));
            assertThat(aia.getMaxUrlsPerCertificate()).isEqualTo(3);
            assertThat(aia.getMaxRequestsPerValidation()).isEqualTo(10);
            assertThat(policy.getAcceptedProtocols()).containsExactly(Protocol.HTTP, Protocol.HTTPS);
            assertThat(policy.getConnectTimeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(policy.getReadTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(policy.getMaxResponseSize()).isEqualTo(DataSize.ofMegabytes(4));
            assertThat(policy.getMaxDownloadDuration()).isEqualTo(Duration.ofSeconds(30));
            assertThat(policy.getMaxDownloadDurationPerValidation()).isEqualTo(Duration.ofSeconds(30));
            assertThat(policy.getMaxRequestsPerValidation()).isEqualTo(3);
        });
    }

    @Test
    void context_WhenValuesAreConfigured_BindsSupportedFormats() {
        contextRunner
                .withPropertyValues(
                        "siva.external-resources.aia.accepted-protocols=HTTPS",
                        "siva.external-resources.aia.connect-timeout=7s",
                        "siva.external-resources.aia.read-timeout=PT1.5S",
                        "siva.external-resources.aia.max-response-size=512KB",
                        "siva.external-resources.aia.max-download-duration=PT2.5S",
                        "siva.external-resources.aia.max-download-duration-per-validation=45s",
                        "siva.external-resources.aia.max-urls-per-certificate=2",
                        "siva.external-resources.aia.max-requests-per-validation=8",
                        "siva.external-resources.signature-policy-document.accepted-protocols=",
                        "siva.external-resources.signature-policy-document.read-timeout=1500",
                        "siva.external-resources.signature-policy-document.max-download-duration=1m",
                        "siva.external-resources.signature-policy-document.max-download-duration-per-validation=PT90S",
                        "siva.external-resources.signature-policy-document.max-requests-per-validation=7")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AIALoaderProperties aia = context.getBean(AIALoaderProperties.class);
                    SignaturePolicyDocumentLoaderProperties policy = context.getBean(SignaturePolicyDocumentLoaderProperties.class);

                    assertThat(aia.getAcceptedProtocols()).containsExactly(Protocol.HTTPS);
                    assertThat(aia.connectTimeoutMillis()).isEqualTo(7000);
                    assertThat(aia.readTimeoutMillis()).isEqualTo(1500);
                    assertThat(aia.maxResponseSizeBytes()).isEqualTo(524288);
                    assertThat(aia.getMaxDownloadDuration()).isEqualTo(Duration.ofMillis(2500));
                    assertThat(aia.getMaxDownloadDurationPerValidation()).isEqualTo(Duration.ofSeconds(45));
                    assertThat(aia.getMaxUrlsPerCertificate()).isEqualTo(2);
                    assertThat(aia.getMaxRequestsPerValidation()).isEqualTo(8);
                    assertThat(policy.getAcceptedProtocols()).isEmpty();
                    assertThat(policy.readTimeoutMillis()).isEqualTo(1500);
                    assertThat(policy.getMaxDownloadDuration()).isEqualTo(Duration.ofMinutes(1));
                    assertThat(policy.getMaxDownloadDurationPerValidation()).isEqualTo(Duration.ofSeconds(90));
                    assertThat(policy.getMaxRequestsPerValidation()).isEqualTo(7);
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {1, Integer.MAX_VALUE})
    void context_WhenValuesAreAtLimit_StartsAndPreservesValues(int value) {
        contextRunner
                .withPropertyValues(
                        "siva.external-resources.aia.connect-timeout=" + value + "ms",
                        "siva.external-resources.aia.read-timeout=" + value + "ms",
                        "siva.external-resources.aia.max-response-size=" + value + "B",
                        "siva.external-resources.aia.max-download-duration=" + value + "ms",
                        "siva.external-resources.aia.max-download-duration-per-validation=" + value + "ms")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AIALoaderProperties aia = context.getBean(AIALoaderProperties.class);

                    assertThat(aia.connectTimeoutMillis()).isEqualTo(value);
                    assertThat(aia.readTimeoutMillis()).isEqualTo(value);
                    assertThat(aia.maxResponseSizeBytes()).isEqualTo(value);
                    assertThat(aia.getMaxDownloadDuration()).isEqualTo(Duration.ofMillis(value));
                    assertThat(aia.getMaxDownloadDurationPerValidation()).isEqualTo(Duration.ofMillis(value));
                });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            siva.external-resources.aia.connect-timeout=0ms                            | connectTimeout         | connect-timeout must be at least 1 ms
            siva.external-resources.aia.connect-timeout=-1ms                           | connectTimeout         | connect-timeout must be at least 1 ms
            siva.external-resources.aia.connect-timeout=1ns                            | connectTimeout         | connect-timeout must be at least 1 ms
            siva.external-resources.aia.connect-timeout=2147483648ms                   | connectTimeout         | connect-timeout must be at most 2147483647 ms
            siva.external-resources.aia.read-timeout=0ms                               | readTimeout            | read-timeout must be at least 1 ms
            siva.external-resources.aia.read-timeout=-1ms                              | readTimeout            | read-timeout must be at least 1 ms
            siva.external-resources.aia.read-timeout=1ns                               | readTimeout            | read-timeout must be at least 1 ms
            siva.external-resources.aia.read-timeout=2147483648ms                      | readTimeout            | read-timeout must be at most 2147483647 ms
            siva.external-resources.aia.max-response-size=0B                           | maxResponseSizeInRange | max-response-size must be at least 1 B and at most 2147483647 B
            siva.external-resources.aia.max-response-size=-1B                          | maxResponseSizeInRange | max-response-size must be at least 1 B and at most 2147483647 B
            siva.external-resources.aia.max-response-size=2GB                          | maxResponseSizeInRange | max-response-size must be at least 1 B and at most 2147483647 B
            siva.external-resources.signature-policy-document.max-response-size=0B     | maxResponseSizeInRange | max-response-size must be at least 1 B and at most 2147483647 B
            siva.external-resources.aia.max-download-duration=0ms                      | maxDownloadDuration    | max-download-duration must be at least 1 ms
            siva.external-resources.aia.max-download-duration=-1ms                     | maxDownloadDuration    | max-download-duration must be at least 1 ms
            siva.external-resources.aia.max-download-duration=1ns                      | maxDownloadDuration    | max-download-duration must be at least 1 ms
            siva.external-resources.aia.max-download-duration=2147483648ms             | maxDownloadDuration    | max-download-duration must be at most 2147483647 ms
            siva.external-resources.signature-policy-document.max-download-duration=0ms | maxDownloadDuration   | max-download-duration must be at least 1 ms
            siva.external-resources.aia.max-download-duration-per-validation=0ms | maxDownloadDurationPerValidation | max-download-duration-per-validation must be at least 1 ms
            siva.external-resources.aia.max-download-duration-per-validation=-1ms | maxDownloadDurationPerValidation | max-download-duration-per-validation must be at least 1 ms
            siva.external-resources.aia.max-download-duration-per-validation=1ns | maxDownloadDurationPerValidation | max-download-duration-per-validation must be at least 1 ms
            siva.external-resources.aia.max-download-duration-per-validation=2147483648ms | maxDownloadDurationPerValidation | max-download-duration-per-validation must be at most 2147483647 ms
            siva.external-resources.signature-policy-document.max-download-duration-per-validation=0ms | maxDownloadDurationPerValidation | max-download-duration-per-validation must be at least 1 ms
            siva.external-resources.aia.max-urls-per-certificate=0                     | maxUrlsPerCertificate    | max-urls-per-certificate must be at least 1
            siva.external-resources.aia.max-urls-per-certificate=-1                    | maxUrlsPerCertificate    | max-urls-per-certificate must be at least 1
            siva.external-resources.aia.max-requests-per-validation=0                  | maxRequestsPerValidation | max-requests-per-validation must be at least 1
            siva.external-resources.aia.max-requests-per-validation=-1                 | maxRequestsPerValidation | max-requests-per-validation must be at least 1
            siva.external-resources.signature-policy-document.max-requests-per-validation=0  | maxRequestsPerValidation | max-requests-per-validation must be at least 1
            siva.external-resources.signature-policy-document.max-requests-per-validation=-1 | maxRequestsPerValidation | max-requests-per-validation must be at least 1
            """)
    void context_WhenValueIsOutOfRange_FailsToStart(String property, String field, String message) {
        contextRunner
                .withPropertyValues(property)
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .hasRootCauseInstanceOf(BindValidationException.class)
                        .hasStackTraceContaining("on field '" + field + "'")
                        .hasStackTraceContaining(message));
    }

    @Test
    void context_WhenAcceptedProtocolsHasEmptyElement_FailsToStart() {
        contextRunner
                .withPropertyValues("siva.external-resources.aia.accepted-protocols=HTTP,")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .hasRootCauseInstanceOf(BindValidationException.class)
                        .hasStackTraceContaining("acceptedProtocols"));
    }

    @Test
    void context_WhenValuesAreEmpty_KeepsDefaults() {
        contextRunner
                .withPropertyValues(
                        "siva.external-resources.aia.connect-timeout=",
                        "siva.external-resources.aia.read-timeout=",
                        "siva.external-resources.aia.max-response-size=",
                        "siva.external-resources.aia.max-download-duration=",
                        "siva.external-resources.aia.max-download-duration-per-validation=",
                        "siva.external-resources.signature-policy-document.max-download-duration-per-validation=",
                        "siva.external-resources.aia.max-urls-per-certificate=",
                        "siva.external-resources.aia.max-requests-per-validation=",
                        "siva.external-resources.signature-policy-document.connect-timeout=",
                        "siva.external-resources.signature-policy-document.read-timeout=",
                        "siva.external-resources.signature-policy-document.max-response-size=",
                        "siva.external-resources.signature-policy-document.max-download-duration=",
                        "siva.external-resources.signature-policy-document.max-requests-per-validation=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AIALoaderProperties aia = context.getBean(AIALoaderProperties.class);
                    SignaturePolicyDocumentLoaderProperties policy = context.getBean(SignaturePolicyDocumentLoaderProperties.class);

                    assertThat(aia.getConnectTimeout()).isEqualTo(Duration.ofSeconds(5));
                    assertThat(aia.getReadTimeout()).isEqualTo(Duration.ofSeconds(10));
                    assertThat(aia.getMaxResponseSize()).isEqualTo(DataSize.ofMegabytes(1));
                    assertThat(aia.getMaxDownloadDuration()).isEqualTo(Duration.ofSeconds(15));
                    assertThat(aia.getMaxDownloadDurationPerValidation()).isEqualTo(Duration.ofSeconds(30));
                    assertThat(aia.getMaxUrlsPerCertificate()).isEqualTo(3);
                    assertThat(aia.getMaxRequestsPerValidation()).isEqualTo(10);
                    assertThat(policy.getConnectTimeout()).isEqualTo(Duration.ofSeconds(5));
                    assertThat(policy.getReadTimeout()).isEqualTo(Duration.ofSeconds(10));
                    assertThat(policy.getMaxResponseSize()).isEqualTo(DataSize.ofMegabytes(4));
                    assertThat(policy.getMaxDownloadDuration()).isEqualTo(Duration.ofSeconds(30));
                    assertThat(policy.getMaxDownloadDurationPerValidation()).isEqualTo(Duration.ofSeconds(30));
                    assertThat(policy.getMaxRequestsPerValidation()).isEqualTo(3);
                });
    }

    @Test
    void context_WhenReadTimeoutIsLongerThanMaxDownloadDuration_StartsAndWarns() {
        TestLog log = new TestLog(ExternalResourceLoaderProperties.class);
        log.reset();
        contextRunner
                .withPropertyValues(
                        "siva.external-resources.aia.read-timeout=20s",
                        "siva.external-resources.aia.max-download-duration=15s")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    log.verifyLogInOrder(is("siva.external-resources.aia.read-timeout (PT20S) is longer than "
                            + "siva.external-resources.aia.max-download-duration (PT15S), read-timeout has no effect"));
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"10s", "15s"})
    void context_WhenReadTimeoutIsNotLongerThanMaxDownloadDuration_DoesNotWarn(String readTimeout) {
        TestLog log = new TestLog(ExternalResourceLoaderProperties.class);
        log.reset();
        contextRunner
                .withPropertyValues(
                        "siva.external-resources.aia.read-timeout=" + readTimeout,
                        "siva.external-resources.aia.max-download-duration=15s")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    log.verifyLogEmpty();
                });
    }

    @Test
    void context_WhenMaxDownloadDurationIsLongerThanMaxDownloadDurationPerValidation_StartsAndWarns() {
        TestLog log = new TestLog(ExternalResourceLoaderProperties.class);
        log.reset();
        contextRunner
                .withPropertyValues(
                        "siva.external-resources.aia.max-download-duration=40s",
                        "siva.external-resources.aia.max-download-duration-per-validation=30s")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    log.verifyLogInOrder(is("siva.external-resources.aia.max-download-duration (PT40S) is longer than "
                            + "siva.external-resources.aia.max-download-duration-per-validation (PT30S), "
                            + "max-download-duration has no effect"));
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"20s", "30s"})
    void context_WhenMaxDownloadDurationIsNotLongerThanMaxDownloadDurationPerValidation_DoesNotWarn(String maxDownloadDuration) {
        TestLog log = new TestLog(ExternalResourceLoaderProperties.class);
        log.reset();
        contextRunner
                .withPropertyValues(
                        "siva.external-resources.aia.max-download-duration=" + maxDownloadDuration,
                        "siva.external-resources.aia.max-download-duration-per-validation=30s")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    log.verifyLogEmpty();
                });
    }

    @EnableConfigurationProperties({AIALoaderProperties.class, SignaturePolicyDocumentLoaderProperties.class})
    static class TestConfiguration {
    }
}
