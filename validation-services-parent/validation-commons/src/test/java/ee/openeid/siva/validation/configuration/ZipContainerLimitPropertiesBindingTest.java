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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import ee.openeid.siva.validation.security.DefaultZipHandlerRegistration;
import eu.europa.esig.dss.asic.common.ZipUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.context.properties.bind.validation.ValidationErrors;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.FieldError;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Objects;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class ZipContainerLimitPropertiesBindingTest {

    private static final long MEGABYTE = 1_048_576;

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ZipContainerHandlerConfiguration.class);

    private final Logger contextLogger = (Logger) LoggerFactory.getLogger(AnnotationConfigApplicationContext.class);
    private final ListAppender<ILoggingEvent> logAppender = new ListAppender<>();

    @BeforeEach
    void captureContextLog() {
        logAppender.start();
        contextLogger.addAppender(logAppender);
        contextLogger.setAdditive(false);
    }

    @AfterEach
    void releaseContextLog() {
        contextLogger.setAdditive(true);
        contextLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    @AfterEach
    void restoreDefaultRegistration() {
        DefaultZipHandlerRegistration.restore();
    }

    @Test
    void defaultLimitsApplyWhenNoPropertyIsSet() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            ZipContainerLimitProperties properties = context.getBean(ZipContainerLimitProperties.class);

            assertThat(properties.maxAllowedEntries()).isEqualTo(1000);
            assertThat(properties.archiveThreshold()).isEqualTo(MEGABYTE);
            assertThat(properties.maxArchiveCompressionRatio()).isEqualTo(100);
            assertThat(properties.archiveDecompressionLimit()).isEqualTo(100 * MEGABYTE);
            assertThat(properties.entryThreshold()).isEqualTo(MEGABYTE);
            assertThat(properties.maxEntryCompressionRatio()).isEqualTo(100);
            assertThat(properties.entryDecompressionLimit()).isEqualTo(100 * MEGABYTE);
        });
    }

    @Test
    void configuredLimitsAreBoundInKebabCaseAndInTheCamelCaseOfTheDeploymentGuide() {
        contextRunner
                .withPropertyValues(
                        "siva.zip-container.max-allowed-entries=10",
                        "siva.zip-container.archive-threshold=512KB",
                        "siva.zip-container.max-archive-compression-ratio=4294967298",
                        "siva.zip-container.archive-decompression-limit=2GB",
                        "siva.zipContainer.entryThreshold=0",
                        "siva.zipContainer.maxEntryCompressionRatio=7",
                        "siva.zipContainer.entryDecompressionLimit=2147483639B")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ZipContainerLimitProperties properties = context.getBean(ZipContainerLimitProperties.class);

                    assertThat(properties.maxAllowedEntries()).isEqualTo(10);
                    assertThat(properties.archiveThreshold()).isEqualTo(524_288);
                    assertThat(properties.maxArchiveCompressionRatio()).isEqualTo(4_294_967_298L);
                    assertThat(properties.archiveDecompressionLimit()).isEqualTo(2_147_483_648L);
                    assertThat(properties.entryThreshold()).isZero();
                    assertThat(properties.maxEntryCompressionRatio()).isEqualTo(7);
                    assertThat(properties.entryDecompressionLimit()).isEqualTo(2_147_483_639L);
                });
    }

    @ParameterizedTest
    @MethodSource("valuesOutsideABound")
    void valueOutsideABoundIsRejectedWhenTheSettingsAreBound(String property, String field, Object rejectedValue) {
        Object builderBeforeTheRun = registeredZipContainerHandlerBuilder();

        contextRunner
                .withPropertyValues(property)
                .run(context -> {
                    assertThat(context).hasFailed();
                    Throwable failure = context.getStartupFailure();

                    assertThat(causalChainOf(failure)).noneMatch(IllegalArgumentException.class::isInstance);
                    assertThat(stackTraceOf(failure)).doesNotContain("Invalid siva.zip-container setting");

                    ValidationErrors validationErrors = bindValidationFailureIn(failure).getValidationErrors();
                    assertThat(validationErrors.getName()).hasToString("siva.zip-container");
                    assertThat(validationErrors.getAllErrors())
                            .singleElement()
                            .isInstanceOfSatisfying(FieldError.class, fieldError -> {
                                assertThat(fieldError.getField()).isEqualTo(field);
                                assertThat(fieldError.getRejectedValue()).isEqualTo(rejectedValue);
                            });
                });

        assertThat(registeredZipContainerHandlerBuilder()).isSameAs(builderBeforeTheRun);
        assertStartUpFailureIsLoggedOnce("Could not bind properties to 'ZipContainerLimitProperties'");
    }

    private static Stream<Arguments> valuesOutsideABound() {
        return Stream.of(
                arguments("siva.zip-container.max-allowed-entries=0", "maxAllowedEntries", 0),
                arguments("siva.zip-container.archive-threshold=-1B", "archiveThreshold", DataSize.ofBytes(-1)),
                arguments("siva.zip-container.max-archive-compression-ratio=0", "maxArchiveCompressionRatio", 0L),
                arguments("siva.zip-container.max-archive-compression-ratio=4294967299", "maxArchiveCompressionRatio", 4_294_967_299L),
                arguments("siva.zip-container.archive-decompression-limit=0B", "archiveDecompressionLimit", DataSize.ofBytes(0)),
                arguments("siva.zip-container.entry-threshold=-1B", "entryThreshold", DataSize.ofBytes(-1)),
                arguments("siva.zip-container.max-entry-compression-ratio=0", "maxEntryCompressionRatio", 0L),
                arguments("siva.zip-container.entry-decompression-limit=0B", "entryDecompressionLimit", DataSize.ofBytes(0)),
                arguments("siva.zip-container.entry-decompression-limit=2147483640B", "entryDecompressionLimit", DataSize.ofBytes(2_147_483_640L))
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "siva.zip-container.max-allowed-entries=1",
            "siva.zip-container.archive-threshold=0B",
            "siva.zip-container.max-archive-compression-ratio=1",
            "siva.zip-container.max-archive-compression-ratio=4294967298",
            "siva.zip-container.archive-decompression-limit=1B",
            "siva.zip-container.entry-threshold=0B",
            "siva.zip-container.max-entry-compression-ratio=1",
            "siva.zip-container.entry-decompression-limit=1B",
            "siva.zip-container.entry-decompression-limit=2147483639B"
    })
    void valueAtABoundStarts(String property) {
        contextRunner
                .withPropertyValues(property)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            siva.zip-container.max-allowed-entries=many            | siva.zip-container.max-allowed-entries
            siva.zip-container.archive-threshold=1XB               | siva.zip-container.archive-threshold
            siva.zip-container.entry-decompression-limit=large     | siva.zip-container.entry-decompression-limit
            """)
    void valueThatCannotBeParsedFailsInBindingWithThePropertyName(String property, String propertyName) {
        contextRunner
                .withPropertyValues(property)
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .hasStackTraceContaining("Failed to bind properties under '" + propertyName + "'"));

        assertStartUpFailureIsLoggedOnce("Could not bind properties to 'ZipContainerLimitProperties'");
    }

    @Test
    void emptySizeKeepsTheDefault() {
        contextRunner
                .withPropertyValues(
                        "siva.zip-container.archive-threshold=",
                        "siva.zip-container.entry-decompression-limit=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ZipContainerLimitProperties properties = context.getBean(ZipContainerLimitProperties.class);

                    assertThat(properties.archiveThreshold()).isEqualTo(MEGABYTE);
                    assertThat(properties.entryDecompressionLimit()).isEqualTo(100 * MEGABYTE);
                });
    }

    @Test
    void thresholdAboveItsDecompressionLimitStarts() {
        contextRunner
                .withPropertyValues(
                        "siva.zip-container.archive-threshold=10MB",
                        "siva.zip-container.archive-decompression-limit=1MB",
                        "siva.zip-container.entry-threshold=10MB",
                        "siva.zip-container.entry-decompression-limit=1MB")
                .run(context -> assertThat(context).hasNotFailed());
    }

    private static Object registeredZipContainerHandlerBuilder() {
        return ReflectionTestUtils.getField(ZipUtils.getInstance(), "zipContainerHandlerBuilder");
    }

    private static Stream<Throwable> causalChainOf(Throwable failure) {
        return Stream.iterate(failure, Objects::nonNull, Throwable::getCause);
    }

    private static BindValidationException bindValidationFailureIn(Throwable failure) {
        return causalChainOf(failure)
                .filter(BindValidationException.class::isInstance)
                .map(BindValidationException.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No BindValidationException in the cause chain", failure));
    }

    private static String stackTraceOf(Throwable failure) {
        StringWriter stackTrace = new StringWriter();
        failure.printStackTrace(new PrintWriter(stackTrace));
        return stackTrace.toString();
    }

    private void assertStartUpFailureIsLoggedOnce(String reason) {
        assertThat(logAppender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains(reason);
        });
    }

}
