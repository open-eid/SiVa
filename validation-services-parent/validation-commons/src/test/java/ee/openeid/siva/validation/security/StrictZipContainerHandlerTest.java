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

package ee.openeid.siva.validation.security;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import ee.openeid.siva.validation.security.zip.StrictZipScan;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import ee.openeid.siva.validation.security.zip.TestZipBuilder.Entry;
import ee.openeid.siva.validation.security.zip.ZipLimits;
import ee.openeid.siva.validation.security.zip.ZipStructure;
import ee.openeid.siva.validation.util.ArrayByteSequence;
import ee.openeid.siva.validation.util.ByteSequence;
import ee.openeid.siva.validation.util.DelegatingByteSequence;
import eu.europa.esig.dss.asic.common.ContainerEntryDocument;
import eu.europa.esig.dss.asic.common.SecureContainerHandler;
import eu.europa.esig.dss.asic.common.ZipContainerHandler;
import eu.europa.esig.dss.enumerations.DigestAlgorithm;
import eu.europa.esig.dss.model.DSSDocument;
import eu.europa.esig.dss.model.DSSException;
import eu.europa.esig.dss.model.DigestDocument;
import eu.europa.esig.dss.model.FileDocument;
import eu.europa.esig.dss.model.InMemoryDocument;
import eu.europa.esig.dss.spi.exception.IllegalInputException;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class StrictZipContainerHandlerTest {

    private static final String REFUSAL_PREFIX = "ZIP container refused: ";
    private static final String VALIDATION_LOGGER_NAME = "ee.openeid.siva.validation";
    private static final String RECOGNISABLE_NAME = "recognisable-entry-name.txt";
    private static final String OTHER_RECOGNISABLE_NAME = "other-recognisable-entry-name.txt";
    private static final List<String> ALPHA_AND_GAMMA_NAMES = List.of("alpha.txt", "gamma.txt");
    private static final String TOTAL_SIZE_OVER_THE_LIMIT = "declared uncompressed total size over the limit";
    private static final String ENTRY_SIZE_OVER_THE_LIMIT = "declared uncompressed entry size over the limit";
    private static final long LARGEST_ARCHIVE_COMPRESSION_RATIO = Long.MAX_VALUE / Integer.MAX_VALUE;

    private static final byte[] ALPHA_CONTENT = ascii("alpha content");
    private static final byte[] GAMMA_CONTENT = ascii("gamma content, gamma content, gamma content, gamma content");
    private static final long GAMMA_COMPRESSED_LENGTH = TestZipBuilder.deflate(GAMMA_CONTENT).length;
    private static final long GAMMA_LOCAL_HEADER_OFFSET = 30 + "alpha.txt".length() + ALPHA_CONTENT.length;
    private static final long ZIP64_MARKER_32 = TestZipBuilder.ZIP64_MARKER_32;
    private static final Date ARCHIVE_CREATION_TIME = Date.from(Instant.parse("2026-01-02T03:04:06Z"));
    private static final ZipLimits BASELINE_SCAN_LIMITS = new ZipLimits(1000,
            archiveSize -> Math.max(1_000_000, 100L * archiveSize), compressedSize -> Integer.MAX_VALUE - 8L);

    private final StrictZipContainerHandler handler = new StrictZipContainerHandler(new TestProperties());
    private final ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
    private final Logger validationLogger = (Logger) LoggerFactory.getLogger(VALIDATION_LOGGER_NAME);
    private Level validationLoggerLevel;

    @BeforeEach
    void attachLogAppender() {
        validationLoggerLevel = validationLogger.getLevel();
        validationLogger.setLevel(Level.ALL);
        logAppender.start();
        validationLogger.addAppender(logAppender);
    }

    @AfterEach
    void detachLogAppender() {
        validationLogger.detachAppender(logAppender);
        logAppender.stop();
        validationLogger.setLevel(validationLoggerLevel);
    }

    @Test
    void archiveFromTheTestBuilderIsExtractedAsSecureContainerHandlerExtractsIt() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("alpha.txt", ALPHA_CONTENT);
        zip.deflated("gamma.txt", GAMMA_CONTENT);
        zip.deflated("delta.txt", ascii("delta content"));
        zip.stored("empty.txt", new byte[0]);
        zip.directory("beta/");
        DSSDocument archive = inMemory(zip);

        assertThat(handler.extractEntryNames(archive))
                .containsExactly("alpha.txt", "gamma.txt", "delta.txt", "empty.txt", "beta/");
        assertExtractedAsSecureContainerHandlerExtractsIt(archive);
    }

    @Test
    void archiveFromZipOutputStreamIsExtractedAsSecureContainerHandlerExtractsIt() throws IOException {
        DSSDocument archive = new InMemoryDocument(zipOutputStreamArchive(), "container.zip");

        assertThat(handler.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt", "beta/");
        assertExtractedAsSecureContainerHandlerExtractsIt(archive);
    }

    @Test
    void centralDirectoryInADifferentOrderYieldsTheStoredOrder() {
        TestZipBuilder zip = new TestZipBuilder();
        Entry alpha = zip.stored("alpha.txt", ALPHA_CONTENT);
        Entry gamma = zip.deflated("gamma.txt", GAMMA_CONTENT);
        Entry delta = zip.deflated("delta.txt", ascii("delta content"));
        zip.centralOrder(delta, gamma, alpha);
        DSSDocument archive = inMemory(zip);

        assertThat(handler.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt", "delta.txt");
        assertThat(handler.extractContainerContent(archive)).extracting(DSSDocument::getName)
                .containsExactly("alpha.txt", "gamma.txt", "delta.txt");
        assertExtractedAsSecureContainerHandlerExtractsIt(archive);
    }

    @Test
    void containerEntryDocumentIsAccepted() {
        DSSDocument nestedArchive = new ContainerEntryDocument(inMemory(alphaAndGamma()));

        assertThat(handler.extractEntryNames(nestedArchive)).containsExactly("alpha.txt", "gamma.txt");
        assertExtractedAsSecureContainerHandlerExtractsIt(nestedArchive);
    }

    @Test
    void containerEntryDocumentIsCheckedByTheSameRules() {
        TestZipBuilder zip = alphaAndGamma();
        zip.stored("alpha.txt", ascii("other content"));
        DSSDocument nestedArchive = new ContainerEntryDocument(inMemory(zip));

        assertRefusedByBothOperations(handler, nestedArchive, "duplicate entry name");
    }

    @Test
    void unreadableContainerEntryDocumentIsRefusedWithTheReadFailureAsCause() {
        DSSDocument nestedArchive = unreadableContainerEntryDocument("nested.zip");

        assertRefusedByBothOperations(handler, nestedArchive, "archive could not be read");
        assertThat(catchThrowable(() -> handler.extractEntryNames(nestedArchive)).getCause())
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("stream failed");
        assertThat(catchThrowable(() -> handler.extractContainerContent(nestedArchive)).getCause())
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("stream failed");
    }

    @Test
    void archiveRefusedByAClassicRuleIsRefusedByTheScanAndTheHandlerWithTheSameDescription() {
        TestZipBuilder duplicateName = alphaAndGamma();
        duplicateName.stored("alpha.txt", ascii("other content"));

        assertRefusedByTheScanAndTheHandlerWithTheSameDescription(duplicateName.build(), "duplicate entry name");
    }

    @Test
    void archiveRefusedByAZip64RuleIsRefusedByTheScanAndTheHandlerWithTheSameDescription() {
        TestZipBuilder differingZip64Value = alphaAndGamma();
        differingZip64Value.zip64EndRecord();
        differingZip64Value.endRecord().totalEntries(3);

        assertRefusedByTheScanAndTheHandlerWithTheSameDescription(differingZip64Value.build(),
                "end record field differs from its ZIP64 value");
    }

    @Test
    void scanReturnsTheLayoutReportOfTheStrictCheckForEveryFormOfTheArchive() throws IOException {
        TestZipBuilder zip = new TestZipBuilder();
        Entry alpha = zip.stored("alpha.txt", ALPHA_CONTENT);
        Entry gamma = zip.deflated("gamma.txt", GAMMA_CONTENT);
        gamma.dataDescriptor(true);
        Entry delta = zip.deflated("delta.txt", ascii("delta content"));
        zip.centralOrder(delta, gamma, alpha);
        zip.comment(ascii("archive comment"));
        zip.zip64EndRecord();
        byte[] bytes = zip.build();
        DSSDocument document = new InMemoryDocument(bytes, "container.zip");

        ZipStructure expected = StrictZipScan.scan(new ArrayByteSequence(bytes), BASELINE_SCAN_LIMITS);

        assertThat(expected.hasZip64EndOfCentralDirectory()).isTrue();
        assertThat(expected.entries()).hasSize(3);
        assertThat(handler.scanArchive(document)).isEqualTo(expected);
        assertThat(handler.scanArchive(new ContainerEntryDocument(document))).isEqualTo(expected);
        assertThat(handler.scanArchive(new ArrayByteSequence(bytes))).isEqualTo(expected);
        assertThat(handler.scanArchive(new DelegatingByteSequence(bytes, DelegatingByteSequence.Failure.NONE)))
                .isEqualTo(expected);
    }

    @Test
    void scanDoesNotRunTheDssExtractionOrItsCrossCheck() {
        byte[] bytes = alphaAndGamma().build();
        DSSDocument document = new InMemoryDocument(bytes, "container.zip");
        StrictZipContainerHandler differingDelegate = handlerDelegatingTo(new StubHandler(List.of("alpha.txt")));
        StrictZipContainerHandler failingDelegate = handlerDelegatingTo(
                new StubHandler(new IllegalArgumentException("Unable to extract entries from zip archive")));

        for (StrictZipContainerHandler scanning : List.of(handlerFailingWhenADelegateIsRequested(), differingDelegate,
                failingDelegate)) {
            assertThat(scanning.scanArchive(document).entries()).extracting(ZipStructure.Entry::name)
                    .containsExactly("alpha.txt", "gamma.txt");
            assertThat(scanning.scanArchive(new ArrayByteSequence(bytes)).entries())
                    .extracting(ZipStructure.Entry::name)
                    .containsExactly("alpha.txt", "gamma.txt");
        }
        assertRefusedByContentExtractionOnly(differingDelegate, document,
                "entries extracted by DSS differ from the entries of the strict check", ALPHA_AND_GAMMA_NAMES);
        assertRefusedByContentExtractionOnly(failingDelegate, document, "DSS extraction failed", ALPHA_AND_GAMMA_NAMES);
    }

    @Test
    void archiveRefusedByARuleIsRefusedByTheScanInEveryForm() {
        TestZipBuilder duplicateName = alphaAndGamma();
        duplicateName.stored("alpha.txt", ascii("other content"));
        TestZipBuilder differingZip64Value = alphaAndGamma();
        differingZip64Value.zip64EndRecord();
        differingZip64Value.endRecord().totalEntries(3);

        assertRefusedByARuleOfTheScanInEveryForm(duplicateName.build(), "duplicate entry name");
        assertRefusedByARuleOfTheScanInEveryForm(differingZip64Value.build(),
                "end record field differs from its ZIP64 value");
    }

    @Test
    void scanRefusesEveryOtherDocumentKind(@TempDir Path directory) throws IOException {
        Path file = Files.write(directory.resolve("container.zip"), alphaAndGamma().build());
        DSSDocument digestDocument = new DigestDocument(DigestAlgorithm.SHA256, new byte[32], "container.zip");
        List<DSSDocument> otherKinds = List.of(digestDocument, new FileDocument(file.toFile()), new InMemoryDocument(),
                new ContainerEntryDocument(digestDocument));

        for (DSSDocument otherKind : otherKinds) {
            assertRefusedByTheScan(() -> handler.scanArchive(otherKind), "unsupported document kind");
        }
    }

    @Test
    void scanRefusesAByteSequenceThatFailsWhileItIsRead() {
        byte[] bytes = alphaAndGamma().build();
        ByteSequence failingOnOpen = new DelegatingByteSequence(bytes, DelegatingByteSequence.Failure.ON_OPEN);
        ByteSequence failingOnRead = new DelegatingByteSequence(bytes, DelegatingByteSequence.Failure.ON_READ);

        assertRefusedByTheScan(() -> handler.scanArchive(failingOnOpen), "archive could not be read");
        assertThat(catchThrowable(() -> handler.scanArchive(failingOnOpen)).getCause())
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("byte source failed");
        assertRefusedByTheScan(() -> handler.scanArchive(failingOnRead), "archive could not be read");
        assertThat(catchThrowable(() -> handler.scanArchive(failingOnRead)).getCause())
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("stream of the byte source failed");
    }

    @Test
    void runtimeExceptionOfAByteSequenceIsNotReportedAsARefusal() {
        IllegalStateException failure = new IllegalStateException("byte source defect");
        ByteSequence failing = new ByteSequence() {
            @Override
            public int length() {
                throw failure;
            }

            @Override
            public byte byteAt(int index) {
                throw failure;
            }
        };

        assertThatThrownBy(() -> handler.scanArchive(failing)).isSameAs(failure);
    }

    @Test
    void scanWithoutAByteSequenceIsACallerError() {
        assertThatThrownBy(() -> handler.scanArchive((ByteSequence) null))
                .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void missingDocumentIsRefusedAsAnUnsupportedDocumentKind() {
        assertRefusedByBothOperations(handlerFailingWhenADelegateIsRequested(), null, "unsupported document kind");
        assertRefusedByTheScan(() -> handler.scanArchive((DSSDocument) null), "unsupported document kind");
    }

    @Test
    void archiveRefusedByTheStrictCheckDoesNotReachTheDssExtraction() {
        TestZipBuilder duplicateName = alphaAndGamma();
        duplicateName.stored("alpha.txt", ascii("other content"));

        assertRefusedByBothOperations(handlerFailingWhenADelegateIsRequested(), inMemory(duplicateName),
                "duplicate entry name");
    }

    @Test
    void scanRefusesAnUnreadableContainerEntryDocument() {
        DSSDocument nestedArchive = unreadableContainerEntryDocument("nested.zip");

        assertRefusedByTheScan(() -> handler.scanArchive(nestedArchive), "archive could not be read");
        assertThat(catchThrowable(() -> handler.scanArchive(nestedArchive)).getCause())
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("stream failed");
    }

    @Test
    void inMemoryDocumentWithoutBytesIsRefused() {
        assertRefusedByBothOperations(handler, new InMemoryDocument(), "unsupported document kind");
    }

    @Test
    void containerEntryDocumentWrappingAnInMemoryDocumentWithoutBytesIsRefused() {
        InMemoryDocument withoutBytes = new InMemoryDocument();
        withoutBytes.setName("nested.zip");
        DSSDocument nestedArchive = new ContainerEntryDocument(withoutBytes);

        assertRefusedByBothOperations(handler, nestedArchive, "unsupported document kind");
        assertThat(catchThrowable(() -> handler.scanArchive(nestedArchive)).getCause())
                .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void containerEntryDocumentWrappingADigestDocumentIsRefused() {
        DSSDocument digestDocument = new DigestDocument(DigestAlgorithm.SHA256, new byte[32], "nested.zip");

        assertRefusedByBothOperations(handler, new ContainerEntryDocument(digestDocument), "unsupported document kind");
    }

    @Test
    void refusalOfAContainerEntryDocumentThatCannotBeOpenedKeepsTheFailureAsItsCause() {
        DSSDocument nestedArchive = new ContainerEntryDocument(
                new DigestDocument(DigestAlgorithm.SHA256, new byte[32], "nested.zip"));

        assertRefusedByTheScan(() -> handler.scanArchive(nestedArchive), "unsupported document kind");
        assertThat(catchThrowable(() -> handler.scanArchive(nestedArchive)).getCause())
                .isExactlyInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void otherExceptionOfAContainerEntryDocumentThatCannotBeOpenedIsNotReportedAsARefusal() {
        IllegalStateException failure = new IllegalStateException("document defect");
        DSSDocument failingToOpen = new InMemoryDocument(new byte[0], "nested.zip") {
            @Override
            public InputStream openStream() {
                throw failure;
            }
        };
        DSSDocument nestedArchive = new ContainerEntryDocument(failingToOpen);

        assertThatThrownBy(() -> handler.extractEntryNames(nestedArchive)).isSameAs(failure);
        assertThatThrownBy(() -> handler.extractContainerContent(nestedArchive)).isSameAs(failure);
        assertThatThrownBy(() -> handler.scanArchive(nestedArchive)).isSameAs(failure);
    }

    @Test
    void containerEntryDocumentWithoutAStreamIsRefused() {
        DSSDocument withoutStream = new InMemoryDocument(new byte[0], "nested.zip") {
            @Override
            public InputStream openStream() {
                return null;
            }
        };

        assertRefusedByBothOperations(handler, new ContainerEntryDocument(withoutStream), "unsupported document kind");
    }

    @Test
    void containerEntryDocumentFailingToOpenItsFileIsNotReportedAsARefusal(@TempDir Path directory) throws IOException {
        Path file = Files.write(directory.resolve("nested.zip"), alphaAndGamma().build());
        DSSDocument nestedArchive = new ContainerEntryDocument(new FileDocument(file.toFile()));
        Files.delete(file);

        assertThatThrownBy(() -> handler.extractEntryNames(nestedArchive))
                .isExactlyInstanceOf(DSSException.class)
                .hasMessageNotContaining(REFUSAL_PREFIX);
        assertThatThrownBy(() -> handler.extractContainerContent(nestedArchive))
                .isExactlyInstanceOf(DSSException.class)
                .hasMessageNotContaining(REFUSAL_PREFIX);
        assertThatThrownBy(() -> handler.scanArchive(nestedArchive))
                .isExactlyInstanceOf(DSSException.class)
                .hasMessageNotContaining(REFUSAL_PREFIX);
    }

    @Test
    void fileDocumentIsRefused(@TempDir Path directory) throws IOException {
        Path file = Files.write(directory.resolve("container.zip"), alphaAndGamma().build());

        assertRefusedByBothOperations(handler, new FileDocument(file.toFile()), "unsupported document kind");
    }

    @Test
    void digestDocumentIsRefused() {
        DSSDocument digestDocument = new DigestDocument(DigestAlgorithm.SHA256, new byte[32], "container.zip");

        assertRefusedByBothOperations(handler, digestDocument, "unsupported document kind");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "made-up archive comment")
    void createdArchiveIsTheOneSecureContainerHandlerCreates(String zipComment) {
        List<DSSDocument> entries = entriesInTheOrderReportSigningPassesThem();

        DSSDocument created = handler.createZipArchive(entries, ARCHIVE_CREATION_TIME, zipComment);

        assertThat(content(created)).isEqualTo(content(
                new SecureContainerHandler().createZipArchive(entries, ARCHIVE_CREATION_TIME, zipComment)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "made-up archive comment")
    void createdArchivePassesTheStrictScanWithTheSameEntries(String zipComment) {
        List<DSSDocument> entries = entriesInTheOrderReportSigningPassesThem();
        List<String> entryNames = entries.stream().map(DSSDocument::getName).toList();

        DSSDocument created = handler.createZipArchive(entries, ARCHIVE_CREATION_TIME, zipComment);

        assertThat(handler.scanArchive(created).entries()).extracting(ZipStructure.Entry::name)
                .containsExactlyElementsOf(entryNames);
        List<DSSDocument> extracted = handler.extractContainerContent(created);
        assertThat(extracted).extracting(DSSDocument::getName).containsExactlyElementsOf(entryNames);
        assertThat(extracted).extracting(StrictZipContainerHandlerTest::content)
                .containsExactlyElementsOf(entries.stream().map(StrictZipContainerHandlerTest::content).toList());
    }

    @Test
    void handlerAcceptsExactlyItsEntryLimit() {
        DSSDocument archive = inMemory(archiveWithEntries(1000));

        assertThat(handler.extractEntryNames(archive)).hasSize(1000);
        assertThat(handler.extractContainerContent(archive)).hasSize(1000);
    }

    @Test
    void handlerRefusesOneEntryAboveItsEntryLimit() {
        assertRefusedByBothOperations(handler, inMemory(archiveWithEntries(1001)), "more entries than allowed");
    }

    @Test
    void lowerEntryLimitRefusesAnArchiveTheHigherLimitAccepts() {
        StrictZipContainerHandler tenEntryHandler = handlerWith(properties -> properties.maxAllowedEntries = 10);

        assertThat(tenEntryHandler.extractEntryNames(inMemory(archiveWithEntries(10)))).hasSize(10);
        assertRefusedByBothOperations(tenEntryHandler, inMemory(archiveWithEntries(11)), "more entries than allowed");
    }

    @Test
    void lowerEntryLimitGovernsTheScan() {
        StrictZipContainerHandler tenEntryHandler = handlerWith(properties -> properties.maxAllowedEntries = 10);
        StrictZipContainerHandler twoThousandEntryHandler = handlerWith(properties -> properties.maxAllowedEntries = 2000);
        byte[] tenEntries = archiveWithEntries(10).build();
        byte[] oneThousandAndOneEntries = archiveWithEntries(1001).build();

        assertThat(tenEntryHandler.scanArchive(inMemory(tenEntries)).entries()).hasSize(10);
        assertThat(tenEntryHandler.scanArchive(new ArrayByteSequence(tenEntries)).entries()).hasSize(10);
        assertRefusedByTheScanInBothForms(tenEntryHandler, archiveWithEntries(11).build(), "more entries than allowed");
        assertThat(twoThousandEntryHandler.scanArchive(inMemory(oneThousandAndOneEntries)).entries()).hasSize(1001);
        assertThat(twoThousandEntryHandler.scanArchive(new ArrayByteSequence(oneThousandAndOneEntries)).entries())
                .hasSize(1001);
    }

    @Test
    void higherEntryLimitGovernsTheCheckAndTheExtraction() {
        StrictZipContainerHandler twoThousandEntryHandler = handlerWith(properties -> properties.maxAllowedEntries = 2000);
        DSSDocument archive = inMemory(archiveWithEntries(1001));

        assertThat(twoThousandEntryHandler.extractEntryNames(archive)).hasSize(1001);
        assertThat(twoThousandEntryHandler.extractContainerContent(archive)).hasSize(1001);
    }

    @Test
    void declaredSizeAboveALoweredArchiveThresholdAndCompressionRatioIsRefused() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.deflated("zeros.bin", new byte[10_000]);
        StrictZipContainerHandler lowLimitHandler = handlerWith(properties -> {
            properties.archiveThreshold = 10;
            properties.maxArchiveCompressionRatio = 1;
        });

        assertRefusedByBothOperations(lowLimitHandler, inMemory(zip), TOTAL_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void declaredSizeAboveTheArchiveThresholdAndCompressionRatioIsRefused() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.deflated("zeros.bin", new byte[2_000_000]);

        assertRefusedByBothOperations(handler, inMemory(zip), TOTAL_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void declaredSizeAboveTheCompressionRatioButBelowTheThresholdIsAccepted() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.deflated("zeros.bin", new byte[500_000]);
        DSSDocument archive = inMemory(zip);

        assertThat(zip.build()).hasSizeLessThan(5_000);
        assertThat(handler.extractEntryNames(archive)).containsExactly("zeros.bin");
        assertExtractedAsSecureContainerHandlerExtractsIt(archive);
    }

    @Test
    void productTooLargeForALongLeavesTheDecompressionLimit() {
        long declared = 30_000;
        byte[] bytes = archiveOfDeflatedZeros(30_000);
        long compressed = TestZipBuilder.deflate(new byte[30_000]).length;

        assertThat(compressed % 2).isZero();
        assertAccepted(handlerWith(properties -> {
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = Long.MAX_VALUE;
            properties.entryDecompressionLimit = declared;
        }), bytes, "zeros.bin");
        assertRefusedWithoutTheDssExtraction(handlerWith(properties -> {
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = Long.MAX_VALUE;
            properties.entryDecompressionLimit = declared - 1;
        }), bytes, ENTRY_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void entryInflatingBeyondItsDeclaredSizeIsRefused() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.deflated("zeros.bin", new byte[10_000]).uncompressedSize(9_999);

        assertRefusedByBothOperations(handler, inMemory(zip), "entry inflates to more than its declared size");
    }

    @Test
    void oneEntryFarAboveTheArchiveCompressionRatioIsAcceptedWhileTheEntryValuesAllowIt() {
        byte[] zeros = new byte[1_500_000];
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("filler.bin", ascii("x".repeat(20_000)));
        zip.deflated("zeros.bin", zeros);
        byte[] bytes = zip.build();
        DSSDocument archive = inMemory(bytes);

        assertThat(20_000L + zeros.length).isGreaterThan(1_000_000).isLessThan(100L * bytes.length);
        assertThat((long) zeros.length).isGreaterThan(100L * TestZipBuilder.deflate(zeros).length);
        assertThat(handler.extractEntryNames(archive)).containsExactly("filler.bin", "zeros.bin");
        assertThat(handler.extractContainerContent(archive)).extracting(DSSDocument::getName)
                .containsExactly("filler.bin", "zeros.bin");
        assertExtractedAsSecureContainerHandlerExtractsIt(archive);
        assertThat(handler.scanArchive(archive).entries()).extracting(ZipStructure.Entry::name)
                .containsExactly("filler.bin", "zeros.bin");
        assertThat(handler.scanArchive(new ArrayByteSequence(bytes)).entries()).extracting(ZipStructure.Entry::name)
                .containsExactly("filler.bin", "zeros.bin");
    }

    @Test
    void entryDeclaringMoreThanTheEntryDecompressionLimitIsRefused() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.deflated("zeros.bin", new byte[10_000]).uncompressedSize(Integer.MAX_VALUE - 7L);
        byte[] bytes = zip.build();
        StrictZipContainerHandler onlyTheEntryDecompressionLimitHandler = handlerWithOnlyTheEntryDecompressionLimit();

        assertRefusedByEveryOperation(onlyTheEntryDecompressionLimitHandler, bytes, ENTRY_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void entryDeclaringExactlyTheEntryDecompressionLimitPassesTheLimits() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.deflated("zeros.bin", new byte[10_000]).uncompressedSize(Integer.MAX_VALUE - 8L);
        byte[] bytes = zip.build();
        StrictZipContainerHandler onlyTheEntryDecompressionLimitHandler = handlerWithOnlyTheEntryDecompressionLimit();

        assertRefusedByEveryOperation(onlyTheEntryDecompressionLimitHandler, bytes,
                "entry content does not match the declared size or checksum");
    }

    @Test
    void archiveTotalAtTheArchiveThresholdIsAcceptedAndOneByteAboveItIsRefused() {
        long declared = 10_000;
        byte[] bytes = archiveOfDeflatedZeros(10_000);
        StrictZipContainerHandler thresholdAtTheTotal = handlerWith(properties -> {
            properties.archiveThreshold = declared;
            properties.maxArchiveCompressionRatio = 1;
        });
        StrictZipContainerHandler thresholdBelowTheTotal = handlerWith(properties -> {
            properties.archiveThreshold = declared - 1;
            properties.maxArchiveCompressionRatio = 1;
        });

        assertThat((long) bytes.length).isLessThan(declared);
        assertAccepted(thresholdAtTheTotal, bytes, "zeros.bin");
        assertThat(thresholdAtTheTotal.extractContainerContent(inMemory(bytes))).extracting(DSSDocument::getName)
                .containsExactly("zeros.bin");
        assertRefusedByEveryOperation(thresholdBelowTheTotal, bytes, TOTAL_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void archiveTotalAtTheProductOfSizeAndRatioIsAcceptedAndOneByteAboveItIsRefused() {
        byte[] atTheProduct = archiveOfDeflatedZerosPaddedTo(200_000, 2000);
        byte[] aboveTheProduct = archiveOfDeflatedZerosPaddedTo(200_001, 2000);
        StrictZipContainerHandler ratioOfOneHundred = handlerWith(properties -> {
            properties.archiveThreshold = 0;
            properties.maxArchiveCompressionRatio = 100;
        });

        assertThat(atTheProduct).hasSize(2000);
        assertThat(aboveTheProduct).hasSize(2000);
        assertAccepted(ratioOfOneHundred, atTheProduct, "zeros.bin");
        assertThat(ratioOfOneHundred.extractContainerContent(inMemory(atTheProduct))).extracting(DSSDocument::getName)
                .containsExactly("zeros.bin");
        assertRefusedByEveryOperation(ratioOfOneHundred, aboveTheProduct, TOTAL_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void archiveTotalAtTheArchiveDecompressionLimitIsAcceptedAndOneByteAboveItIsRefused() {
        long declared = 10_000;
        byte[] bytes = archiveOfDeflatedZeros(10_000);
        StrictZipContainerHandler limitAtTheTotal = handlerWith(properties -> {
            properties.archiveThreshold = 0;
            properties.maxArchiveCompressionRatio = 1_000_000;
            properties.archiveDecompressionLimit = declared;
        });
        StrictZipContainerHandler limitBelowTheTotal = handlerWith(properties -> {
            properties.archiveThreshold = 0;
            properties.maxArchiveCompressionRatio = 1_000_000;
            properties.archiveDecompressionLimit = declared - 1;
        });

        assertThat(bytes.length * 1_000_000L).isGreaterThan(declared);
        assertAccepted(limitAtTheTotal, bytes, "zeros.bin");
        assertRefusedByEveryOperation(limitBelowTheTotal, bytes, TOTAL_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void entrySizeAtTheEntryThresholdIsAcceptedAndOneByteAboveItIsRefused() {
        long declared = 10_000;
        byte[] bytes = archiveOfDeflatedZeros(10_000);
        long compressed = TestZipBuilder.deflate(new byte[10_000]).length;
        StrictZipContainerHandler thresholdAtTheEntrySize = handlerWith(properties -> {
            properties.entryThreshold = declared;
            properties.maxEntryCompressionRatio = 1;
        });
        StrictZipContainerHandler thresholdBelowTheEntrySize = handlerWith(properties -> {
            properties.entryThreshold = declared - 1;
            properties.maxEntryCompressionRatio = 1;
        });

        assertThat(compressed).isLessThan(declared);
        assertAccepted(thresholdAtTheEntrySize, bytes, "zeros.bin");
        assertRefusedByEveryOperation(thresholdBelowTheEntrySize, bytes, ENTRY_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void entrySizeAtTheProductOfCompressedSizeAndRatioPassesAndOneByteAboveItIsRefused() {
        TestZipBuilder stored = new TestZipBuilder();
        stored.stored("alpha.txt", ALPHA_CONTENT);
        long compressed = TestZipBuilder.deflate(new byte[10_000]).length;
        TestZipBuilder atTheProduct = new TestZipBuilder();
        atTheProduct.deflated("zeros.bin", new byte[10_000]).uncompressedSize(compressed * 1000L);
        TestZipBuilder aboveTheProduct = new TestZipBuilder();
        aboveTheProduct.deflated("zeros.bin", new byte[10_000]).uncompressedSize(compressed * 1000L + 1);
        StrictZipContainerHandler ratioOfOne = handlerWith(properties -> {
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = 1;
        });
        StrictZipContainerHandler ratioOfOneThousand = handlerWith(properties -> {
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = 1000;
        });

        assertThat(compressed * 1000L).isGreaterThan(10_000);
        assertAccepted(ratioOfOne, stored.build(), "alpha.txt");
        assertRefusedByEveryOperation(ratioOfOneThousand, aboveTheProduct.build(), ENTRY_SIZE_OVER_THE_LIMIT);
        assertRefusedByEveryOperation(ratioOfOneThousand, atTheProduct.build(),
                "entry content does not match the declared size or checksum");
    }

    @Test
    void entrySizeAtTheEntryDecompressionLimitIsAcceptedAndOneByteAboveItIsRefused() {
        long declared = 10_000;
        byte[] bytes = archiveOfDeflatedZeros(10_000);
        long compressed = TestZipBuilder.deflate(new byte[10_000]).length;
        StrictZipContainerHandler limitAtTheEntrySize = handlerWith(properties -> {
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = 1_000_000;
            properties.entryDecompressionLimit = declared;
        });
        StrictZipContainerHandler limitBelowTheEntrySize = handlerWith(properties -> {
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = 1_000_000;
            properties.entryDecompressionLimit = declared - 1;
        });

        assertThat(compressed * 1_000_000L).isGreaterThan(declared);
        assertAccepted(limitAtTheEntrySize, bytes, "zeros.bin");
        assertRefusedByEveryOperation(limitBelowTheEntrySize, bytes, ENTRY_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void entryOverItsAllowedSizeIsRefusedWhileTheTotalStaysInsideTheArchiveLimit() {
        long declared = 10_000;
        byte[] bytes = archiveOfDeflatedZeros(10_000);
        StrictZipContainerHandler entryRatioOfOne = handlerWith(properties -> {
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = 1;
        });

        assertThat(declared).isLessThan(1_000_000);
        assertRefusedByEveryOperation(entryRatioOfOne, bytes, ENTRY_SIZE_OVER_THE_LIMIT);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 1_000_000})
    void thresholdAboveItsDecompressionLimitLeavesTheDecompressionLimit(long maxCompressionRatio) {
        long declared = 10_000;
        byte[] bytes = archiveOfDeflatedZeros(10_000);

        assertAccepted(handlerWith(properties -> {
            properties.archiveThreshold = Long.MAX_VALUE;
            properties.maxArchiveCompressionRatio = maxCompressionRatio;
            properties.archiveDecompressionLimit = declared;
        }), bytes, "zeros.bin");
        assertRefusedWithoutTheDssExtraction(handlerWith(properties -> {
            properties.archiveThreshold = Long.MAX_VALUE;
            properties.maxArchiveCompressionRatio = maxCompressionRatio;
            properties.archiveDecompressionLimit = declared - 1;
        }), bytes, TOTAL_SIZE_OVER_THE_LIMIT);
        assertAccepted(handlerWith(properties -> {
            properties.entryThreshold = Long.MAX_VALUE;
            properties.maxEntryCompressionRatio = maxCompressionRatio;
            properties.entryDecompressionLimit = declared;
        }), bytes, "zeros.bin");
        assertRefusedWithoutTheDssExtraction(handlerWith(properties -> {
            properties.entryThreshold = Long.MAX_VALUE;
            properties.maxEntryCompressionRatio = maxCompressionRatio;
            properties.entryDecompressionLimit = declared - 1;
        }), bytes, ENTRY_SIZE_OVER_THE_LIMIT);
    }

    @Test
    void propertiesAreReadOnceWhenTheHandlerIsCreated() {
        byte[] bytes = alphaAndGamma().build();
        TestProperties properties = new TestProperties();

        StrictZipContainerHandler created = new StrictZipContainerHandler(properties);

        assertThat(properties.accessorCalls.values()).hasSize(7).containsOnly(1);
        created.scanArchive(inMemory(bytes));
        created.scanArchive(new ArrayByteSequence(bytes));
        created.extractEntryNames(inMemory(bytes));
        created.extractContainerContent(inMemory(bytes));
        assertThat(properties.accessorCalls.values()).hasSize(7).containsOnly(1);
    }

    @Test
    void propertiesChangedAfterCreationDoNotChangeTheHandler() {
        TestProperties properties = new TestProperties();
        properties.maxAllowedEntries = 10;
        StrictZipContainerHandler created = new StrictZipContainerHandler(properties);

        properties.maxAllowedEntries = 1;
        properties.archiveThreshold = 0;
        properties.maxArchiveCompressionRatio = 1;
        properties.archiveDecompressionLimit = 1;
        properties.entryThreshold = 0;
        properties.maxEntryCompressionRatio = 1;
        properties.entryDecompressionLimit = 1;

        assertThat(created.extractEntryNames(inMemory(archiveWithEntries(10)))).hasSize(10);
        assertThat(created.extractContainerContent(inMemory(archiveWithEntries(10)))).hasSize(10);
        assertRefusedByBothOperations(created, inMemory(archiveWithEntries(11)), "more entries than allowed");
    }

    @Test
    void archiveThresholdGovernsTheDssExtraction() {
        long declared = 2_000_000;
        byte[] bytes = archiveOfDeflatedZeros(2_000_000);
        StrictZipContainerHandler highThreshold = handlerWith(properties -> {
            properties.archiveThreshold = 10_000_000;
            properties.maxArchiveCompressionRatio = 1;
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = 1_000_000;
        });

        assertThat(declared).isGreaterThan(1_000_000).isGreaterThan(100L * bytes.length).isGreaterThan(bytes.length);
        assertThat(highThreshold.extractContainerContent(inMemory(bytes))).extracting(DSSDocument::getName)
                .containsExactly("zeros.bin");
    }

    @Test
    void archiveCompressionRatioGovernsTheDssExtraction() {
        long declared = 1_500_000;
        byte[] bytes = archiveOfDeflatedZeros(1_500_000);
        StrictZipContainerHandler highRatio = handlerWith(properties -> {
            properties.archiveThreshold = 0;
            properties.maxArchiveCompressionRatio = 2000;
        });

        assertThat(declared).isGreaterThan(100L * bytes.length).isLessThanOrEqualTo(2000L * bytes.length);
        assertThat(highRatio.extractContainerContent(inMemory(bytes))).extracting(DSSDocument::getName)
                .containsExactly("zeros.bin");
    }

    @ParameterizedTest
    @MethodSource("brokenLimits")
    void handlerCannotBeCreatedWithABrokenLimit(BrokenLimit brokenLimit) {
        assertThatThrownBy(() -> handlerWith(brokenLimit.adjustment()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(DSSException.class)
                .hasMessage(brokenLimit.message())
                .message().doesNotStartWith(REFUSAL_PREFIX);
    }

    @Test
    void messagesOfBrokenLimitsAreDistinctAndNameTheirSetting() {
        List<BrokenLimit> brokenLimits = brokenLimits();

        assertThat(brokenLimits.stream().map(StrictZipContainerHandlerTest::messageThrownFor).distinct()).hasSize(9);
        assertThat(brokenLimits).allSatisfy(
                brokenLimit -> assertThat(messageThrownFor(brokenLimit)).startsWith(brokenLimit.setting() + " "));
    }

    @Test
    void largestAllowedArchiveCompressionRatioIsAcceptedByEveryOperation() {
        byte[] bytes = archiveOfDeflatedZeros(10_000);
        StrictZipContainerHandler largestRatio = handlerWith(properties -> {
            properties.archiveThreshold = 0;
            properties.maxArchiveCompressionRatio = LARGEST_ARCHIVE_COMPRESSION_RATIO;
        });

        assertAccepted(largestRatio, bytes, "zeros.bin");
        assertThat(largestRatio.extractContainerContent(inMemory(bytes))).extracting(DSSDocument::getName)
                .containsExactly("zeros.bin");
    }

    @Test
    void handlerIsCreatedWithTheSmallestAllowedLimits() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("empty.txt", new byte[0]);
        byte[] bytes = zip.build();

        StrictZipContainerHandler smallestLimits = handlerWith(properties -> {
            properties.maxAllowedEntries = 1;
            properties.archiveThreshold = 0;
            properties.maxArchiveCompressionRatio = 1;
            properties.archiveDecompressionLimit = 1;
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = 1;
            properties.entryDecompressionLimit = 1;
        });

        assertThat(smallestLimits.scanArchive(inMemory(bytes)).entries()).extracting(ZipStructure.Entry::name)
                .containsExactly("empty.txt");
        assertThat(smallestLimits.scanArchive(new ArrayByteSequence(bytes)).entries())
                .extracting(ZipStructure.Entry::name)
                .containsExactly("empty.txt");
    }

    @Test
    void handlerIsCreatedWithTheLargestAllowedDecompressionLimits() {
        assertThatCode(() -> handlerWith(properties -> {
            properties.entryDecompressionLimit = Integer.MAX_VALUE - 8;
            properties.archiveDecompressionLimit = Long.MAX_VALUE;
        })).doesNotThrowAnyException();
    }

    @Test
    void handlerCannotBeCreatedWithoutProperties() {
        assertThatThrownBy(() -> new StrictZipContainerHandler(null))
                .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void delegateReturningDifferentNamesIsRefusedByContentExtraction() {
        StrictZipContainerHandler crossChecked = handlerDelegatingTo(new StubHandler(List.of("alpha.txt", "other.txt")));

        assertRefusedByContentExtractionOnly(crossChecked, inMemory(alphaAndGamma()),
                "entries extracted by DSS differ from the entries of the strict check", ALPHA_AND_GAMMA_NAMES);
    }

    @Test
    void delegateReturningFewerNamesIsRefusedByContentExtraction() {
        StrictZipContainerHandler crossChecked = handlerDelegatingTo(new StubHandler(List.of("alpha.txt")));

        assertRefusedByContentExtractionOnly(crossChecked, inMemory(alphaAndGamma()),
                "entries extracted by DSS differ from the entries of the strict check", ALPHA_AND_GAMMA_NAMES);
    }

    @Test
    void delegateReturningTheNamesInAnotherOrderIsRefusedByContentExtraction() {
        StrictZipContainerHandler crossChecked = handlerDelegatingTo(new StubHandler(List.of("gamma.txt", "alpha.txt")));

        assertRefusedByContentExtractionOnly(crossChecked, inMemory(alphaAndGamma()),
                "entries extracted by DSS differ from the entries of the strict check", ALPHA_AND_GAMMA_NAMES);
    }

    @Test
    void delegateReturningAnEntryTheStrictCheckDidNotFindIsRefusedByContentExtraction() {
        StrictZipContainerHandler crossChecked = handlerDelegatingTo(
                new StubHandler(List.of("alpha.txt", "gamma.txt", "extra.txt")));

        assertRefusedByContentExtractionOnly(crossChecked, inMemory(alphaAndGamma()),
                "entries extracted by DSS differ from the entries of the strict check", ALPHA_AND_GAMMA_NAMES);
    }

    @Test
    void delegateReturningAnEntryTwiceIsRefusedByContentExtraction() {
        StrictZipContainerHandler crossChecked = handlerDelegatingTo(
                new StubHandler(List.of("alpha.txt", "gamma.txt", "gamma.txt")));

        assertRefusedByContentExtractionOnly(crossChecked, inMemory(alphaAndGamma()),
                "entries extracted by DSS differ from the entries of the strict check", ALPHA_AND_GAMMA_NAMES);
    }

    @Test
    void otherExceptionOfTheDelegateIsNotReportedAsARefusal() {
        IllegalStateException failure = new IllegalStateException("delegate defect");
        StrictZipContainerHandler failing = handlerDelegatingTo(new StubHandler(failure));
        DSSDocument archive = inMemory(alphaAndGamma());

        assertThatThrownBy(() -> failing.extractContainerContent(archive)).isSameAs(failure);
        assertThat(failing.extractEntryNames(archive)).isEqualTo(ALPHA_AND_GAMMA_NAMES);
    }

    @Test
    void everyCallGetsItsOwnDssHandler() {
        assertThat(handler.newSecureContainerHandler())
                .isExactlyInstanceOf(SecureContainerHandler.class)
                .isNotSameAs(handler.newSecureContainerHandler());
    }

    @Test
    void listedEntryNamesCannotBeModified() {
        List<String> names = handler.extractEntryNames(inMemory(alphaAndGamma()));

        assertThatThrownBy(() -> names.add("other.txt")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void delegateReturningTheSameNamesIsAccepted() {
        StrictZipContainerHandler crossChecked = handlerDelegatingTo(new StubHandler(List.of("alpha.txt", "gamma.txt")));
        DSSDocument archive = inMemory(alphaAndGamma());

        assertThat(crossChecked.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt");
        assertThat(crossChecked.extractContainerContent(archive)).extracting(DSSDocument::getName)
                .containsExactly("alpha.txt", "gamma.txt");
    }

    @Test
    void delegateFailureIsRefusedWithTheOriginalExceptionAsCause() {
        List<RuntimeException> delegateFailures = List.of(
                new IllegalInputException("Zip Bomb detected in the ZIP container. Validation is interrupted."),
                new IllegalArgumentException("Unable to extract entries from zip archive"),
                new DSSException("Unable to close entry"));
        DSSDocument archive = inMemory(alphaAndGamma());

        for (RuntimeException delegateFailure : delegateFailures) {
            StrictZipContainerHandler failing = handlerDelegatingTo(new StubHandler(delegateFailure));

            assertRefusedByContentExtractionOnly(failing, archive, "DSS extraction failed", ALPHA_AND_GAMMA_NAMES);
            assertThat(catchThrowable(() -> failing.extractContainerContent(archive))).hasCause(delegateFailure);
        }
    }

    @Test
    void entryNamesAreListedWithoutTheDssExtraction() {
        TestZipBuilder zip = new TestZipBuilder();
        Entry alpha = zip.stored("alpha.txt", ALPHA_CONTENT);
        Entry gamma = zip.deflated("gamma.txt", GAMMA_CONTENT);
        Entry delta = zip.deflated("delta.txt", ascii("delta content"));
        zip.centralOrder(delta, gamma, alpha);
        DSSDocument archive = inMemory(zip);
        StrictZipContainerHandler withoutDelegate = handlerFailingWhenADelegateIsRequested();
        StrictZipContainerHandler failingDelegate = handlerDelegatingTo(
                new StubHandler(new IllegalArgumentException("Unable to extract entries from zip archive")));

        for (StrictZipContainerHandler listing : List.of(withoutDelegate, failingDelegate)) {
            assertThat(listing.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt", "delta.txt");
            assertThat(listing.extractEntryNames(new ContainerEntryDocument(archive)))
                    .containsExactly("alpha.txt", "gamma.txt", "delta.txt");
        }
    }

    @Test
    void entryNamesAreListedForAnArchiveWhoseContentExtractionIsRefused() {
        DSSDocument archive = inMemory(alphaAndGamma());
        StrictZipContainerHandler differentNames = handlerDelegatingTo(new StubHandler(List.of("alpha.txt", "other.txt")));
        StrictZipContainerHandler fewerNames = handlerDelegatingTo(new StubHandler(List.of("alpha.txt")));
        StrictZipContainerHandler failingDelegate = handlerDelegatingTo(
                new StubHandler(new IllegalArgumentException("Unable to extract entries from zip archive")));

        for (StrictZipContainerHandler crossChecked : List.of(differentNames, fewerNames)) {
            assertThat(crossChecked.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt");
            assertThatThrownBy(() -> crossChecked.extractContainerContent(archive))
                    .isExactlyInstanceOf(DSSException.class)
                    .hasMessage("ZIP container refused: entries extracted by DSS differ from the entries of the strict check");
        }
        assertThat(failingDelegate.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt");
        assertThatThrownBy(() -> failingDelegate.extractContainerContent(archive))
                .isExactlyInstanceOf(DSSException.class)
                .hasMessage("ZIP container refused: DSS extraction failed");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dataDescriptorFormsAreExtractedAsSecureContainerHandlerExtractsThem(boolean withSignature) {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("alpha.txt", ALPHA_CONTENT);
        zip.deflated("gamma.txt", GAMMA_CONTENT).dataDescriptor(withSignature);
        zip.deflated("delta.txt", ascii("delta content")).dataDescriptorWithLocalValues(withSignature);
        zip.deflated("omega.txt", ascii("omega content"));
        DSSDocument archive = inMemory(zip);

        assertThat(handler.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt", "delta.txt", "omega.txt");
        assertExtractedAsSecureContainerHandlerExtractsIt(archive);
    }

    @Test
    void unknownExtraFieldsAreExtractedAsSecureContainerHandlerExtractsThem() {
        TestZipBuilder zip = alphaAndGamma();
        Entry delta = zip.deflated("delta.txt", ascii("delta content"));
        delta.local().extra(TestZipBuilder.extraField(0xCAFE, ascii("local")));
        delta.central().extra(TestZipBuilder.extraField(0xCAFE, ascii("central")));
        DSSDocument archive = inMemory(zip);

        assertThat(handler.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt", "delta.txt");
        assertExtractedAsSecureContainerHandlerExtractsIt(archive);
    }

    @Test
    void archiveWithACommentIsExtractedAsSecureContainerHandlerExtractsIt() {
        DSSDocument archive = inMemory(alphaAndGamma().comment(ascii("an archive comment")));

        assertThat(handler.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt");
        assertExtractedAsSecureContainerHandlerExtractsIt(archive);
    }

    @Test
    void nonAsciiEntryNameWithTheUtf8FlagIsExtractedAsSecureContainerHandlerExtractsIt() {
        TestZipBuilder zip = alphaAndGamma();
        zip.deflated("dälta.txt", ascii("delta content")).flags(TestZipBuilder.FLAG_UTF8_NAME);
        DSSDocument archive = inMemory(zip);

        assertThat(handler.extractEntryNames(archive)).containsExactly("alpha.txt", "gamma.txt", "dälta.txt");
        assertExtractedAsSecureContainerHandlerExtractsIt(archive);
    }

    @Test
    void entriesWithBothSizesInAZip64ExtraFieldAreExtractedAsWithoutZip64() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("alpha.txt", ALPHA_CONTENT).uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(TestZipBuilder.zip64ExtraField(ALPHA_CONTENT.length, ALPHA_CONTENT.length));
        zip.deflated("gamma.txt", GAMMA_CONTENT).uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(gammaSizesInAZip64ExtraField());

        assertExtractedAsAlphaAndGammaWithoutZip64(inMemory(zip));
    }

    @Test
    void localHeaderWithOnlyTheUncompressedSizeAtItsMarkerValueIsExtractedAsWithoutZip64() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("alpha.txt", ALPHA_CONTENT);
        zip.deflated("gamma.txt", GAMMA_CONTENT).local().uncompressedSize(ZIP64_MARKER_32)
                .extra(gammaSizesInAZip64ExtraField());

        assertExtractedAsAlphaAndGammaWithoutZip64(inMemory(zip));
    }

    @Test
    void localHeaderWithOnlyTheCompressedSizeAtItsMarkerValueIsExtractedAsWithoutZip64() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("alpha.txt", ALPHA_CONTENT);
        zip.deflated("gamma.txt", GAMMA_CONTENT).local().compressedSize(ZIP64_MARKER_32)
                .extra(gammaSizesInAZip64ExtraField());

        assertExtractedAsAlphaAndGammaWithoutZip64(inMemory(zip));
    }

    @Test
    void zip64ExtraFieldBehindAnUnknownExtraFieldIsExtractedAsWithoutZip64() {
        byte[] unknownThenZip64 = concat(TestZipBuilder.extraField(0xCAFE, ascii("unknown")), gammaSizesInAZip64ExtraField());
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("alpha.txt", ALPHA_CONTENT);
        zip.deflated("gamma.txt", GAMMA_CONTENT).uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(unknownThenZip64);

        assertExtractedAsAlphaAndGammaWithoutZip64(inMemory(zip));
    }

    @Test
    void centralRecordWithOnlyTheLocalHeaderOffsetInZip64IsExtractedAsWithoutZip64() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("alpha.txt", ALPHA_CONTENT);
        zip.deflated("gamma.txt", GAMMA_CONTENT).central().localHeaderOffset(ZIP64_MARKER_32)
                .extra(TestZipBuilder.zip64ExtraField(GAMMA_LOCAL_HEADER_OFFSET));

        assertExtractedAsAlphaAndGammaWithoutZip64(inMemory(zip));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dataDescriptorEntryWithAZip64ExtraFieldOnlyInItsCentralRecordIsExtractedAsWithoutZip64(boolean withSignature) {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("alpha.txt", ALPHA_CONTENT);
        zip.deflated("gamma.txt", GAMMA_CONTENT).dataDescriptor(withSignature).central()
                .uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32).extra(gammaSizesInAZip64ExtraField());

        assertExtractedAsAlphaAndGammaWithoutZip64(inMemory(zip));
    }

    @Test
    void zip64EndRecordsBehindAnEndRecordHoldingOnlyMarkerValuesAreExtractedAsWithoutZip64() {
        TestZipBuilder zip = alphaAndGamma();
        zip.zip64EndRecord();

        assertExtractedAsAlphaAndGammaWithoutZip64(inMemory(zip));
    }

    @Test
    void zip64EndRecordsBehindAnEndRecordWithASingleMarkerValueAreExtractedAsWithoutZip64() {
        TestZipBuilder zip = alphaAndGamma();
        zip.zip64EndRecord();
        zip.endRecord().realEntriesOnDisk().realTotalEntries().realDirectorySize();

        assertExtractedAsAlphaAndGammaWithoutZip64(inMemory(zip));
    }

    @Test
    void refusalExposesNothingFromTheArchive() {
        for (RefusedArchive refused : refusedArchivesWithRecognisableNames()) {
            List<Object> returned = new ArrayList<>();

            Throwable fromContent = catchThrowable(() -> returned.add(refused.handler().extractContainerContent(refused.archive())));

            assertRefusalNamesOnlyTheRule(fromContent, refused.description());
            if (refused.refusedByTheScan()) {
                Throwable fromNames = catchThrowable(() -> returned.add(refused.handler().extractEntryNames(refused.archive())));
                assertRefusalNamesOnlyTheRule(fromNames, refused.description());
                assertScanRefusalExposesNothingFromTheArchive(refused);
            } else {
                assertThat(refused.handler().extractEntryNames(refused.archive()))
                        .containsExactly(RECOGNISABLE_NAME, OTHER_RECOGNISABLE_NAME);
            }
            assertThat(returned).isEmpty();
        }
        assertThat(logAppender.list).isEmpty();
    }

    @Test
    void acceptedArchiveIsNotLogged() {
        byte[] bytes = archiveWithRecognisableNames().build();
        DSSDocument archive = inMemory(bytes);

        handler.extractEntryNames(archive);
        handler.extractContainerContent(archive);
        handler.scanArchive(archive);
        handler.scanArchive(new ArrayByteSequence(bytes));

        assertThat(logAppender.list).isEmpty();
    }

    @Test
    void concurrentCallsOnOneHandlerDoNotInfluenceEachOther() throws Exception {
        TestZipBuilder duplicate = alphaAndGamma();
        duplicate.stored("alpha.txt", ascii("other content"));
        DSSDocument refused = inMemory(duplicate);
        List<DSSDocument> accepted = List.of(inMemory(alphaAndGamma()), inMemory(archiveWithRecognisableNames()),
                inMemory(archiveWithEntries(7)), inMemory(archiveOfDeflatedZeros(50_000)));
        assertThat(accepted).extracting(handler::extractEntryNames).doesNotHaveDuplicates();
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Void>> calls = new ArrayList<>();
        for (DSSDocument archive : accepted) {
            calls.add(repeatedExtractionOf(archive, start));
        }
        calls.add(() -> {
            start.await();
            for (int i = 0; i < 300; i++) {
                assertRefusedByBothOperations(handler, refused, "duplicate entry name");
                assertRefusedByTheScan(() -> handler.scanArchive(refused), "duplicate entry name");
            }
            return null;
        });
        ExecutorService executor = Executors.newFixedThreadPool(calls.size());
        try {
            List<Future<Void>> results = new ArrayList<>();
            for (Callable<Void> call : calls) {
                results.add(executor.submit(call));
            }
            start.countDown();

            for (Future<Void> result : results) {
                result.get(1, TimeUnit.MINUTES);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private Callable<Void> repeatedExtractionOf(DSSDocument archive, CountDownLatch start) {
        List<String> names = handler.extractEntryNames(archive);
        List<byte[]> contents = handler.extractContainerContent(archive).stream()
                .map(StrictZipContainerHandlerTest::content)
                .toList();
        return () -> {
            start.await();
            for (int i = 0; i < 300; i++) {
                assertThat(handler.extractEntryNames(archive)).isEqualTo(names);
                assertThat(handler.extractContainerContent(archive)).extracting(StrictZipContainerHandlerTest::content)
                        .containsExactlyElementsOf(contents);
                assertThat(handler.scanArchive(archive).entries()).extracting(ZipStructure.Entry::name)
                        .isEqualTo(names);
            }
            return null;
        };
    }

    private List<RefusedArchive> refusedArchivesWithRecognisableNames() {
        TestZipBuilder trailingByte = archiveWithRecognisableNames().bytesAfterEndRecord(new byte[] {0});
        TestZipBuilder duplicateName = archiveWithRecognisableNames();
        duplicateName.stored(RECOGNISABLE_NAME, ascii("other content"));
        TestZipBuilder hiddenEntry = archiveWithRecognisableNames();
        hiddenEntry.stored("hidden-" + RECOGNISABLE_NAME, ascii("hidden content")).omitFromCentralDirectory();
        TestZipBuilder wrongChecksum = new TestZipBuilder();
        wrongChecksum.stored(RECOGNISABLE_NAME, ALPHA_CONTENT).crc(0);
        wrongChecksum.deflated(OTHER_RECOGNISABLE_NAME, GAMMA_CONTENT);
        TestZipBuilder differingZip64Value = archiveWithRecognisableNames();
        differingZip64Value.zip64EndRecord();
        differingZip64Value.endRecord().totalEntries(3);
        StrictZipContainerHandler differingDelegate = handlerDelegatingTo(new StubHandler(List.of(RECOGNISABLE_NAME)));
        StrictZipContainerHandler failingDelegate = handlerDelegatingTo(
                new StubHandler(new IllegalArgumentException("Unable to extract entries from zip archive")));
        return List.of(
                new RefusedArchive(handler, new DigestDocument(DigestAlgorithm.SHA256, new byte[32], RECOGNISABLE_NAME),
                        "unsupported document kind", true),
                new RefusedArchive(handler, unreadableContainerEntryDocument(RECOGNISABLE_NAME),
                        "archive could not be read", true),
                new RefusedArchive(handler, inMemory(trailingByte),
                        "end of central directory record and its comment do not reach exactly to the end of the archive",
                        true),
                new RefusedArchive(handler, inMemory(duplicateName), "duplicate entry name", true),
                new RefusedArchive(handler, inMemory(hiddenEntry),
                        "data between the last entry and the central directory", true),
                new RefusedArchive(handler, inMemory(wrongChecksum),
                        "entry content does not match the declared size or checksum", true),
                new RefusedArchive(handler, inMemory(differingZip64Value),
                        "end record field differs from its ZIP64 value", true),
                new RefusedArchive(differingDelegate, inMemory(archiveWithRecognisableNames()),
                        "entries extracted by DSS differ from the entries of the strict check", false),
                new RefusedArchive(failingDelegate, inMemory(archiveWithRecognisableNames()),
                        "DSS extraction failed", false));
    }

    private static void assertScanRefusalExposesNothingFromTheArchive(RefusedArchive refused) {
        List<Object> returned = new ArrayList<>();

        Throwable fromDocument = catchThrowable(() -> returned.add(refused.handler().scanArchive(refused.archive())));

        assertRefusalNamesOnlyTheRule(fromDocument, refused.description());
        if (refused.archive() instanceof InMemoryDocument inMemoryDocument) {
            ByteSequence bytes = new ArrayByteSequence(inMemoryDocument.getBytes());
            Throwable fromBytes = catchThrowable(() -> returned.add(refused.handler().scanArchive(bytes)));
            assertRefusalNamesOnlyTheRule(fromBytes, refused.description());
        }
        assertThat(returned).isEmpty();
    }

    private static void assertRefusalNamesOnlyTheRule(Throwable refusal, String description) {
        assertThat(refusal).isExactlyInstanceOf(DSSException.class).hasMessage(REFUSAL_PREFIX + description);
        assertThat(refusal.getMessage()).isNotEqualTo("Document format not recognized/handled");
        for (Throwable throwable = refusal; throwable != null; throwable = throwable.getCause()) {
            assertThat(throwable.getMessage())
                    .doesNotContain(RECOGNISABLE_NAME, OTHER_RECOGNISABLE_NAME)
                    .doesNotContain("Document format not recognized/handled");
        }
    }

    private void assertExtractedAsSecureContainerHandlerExtractsIt(DSSDocument archive) {
        List<DSSDocument> extracted = handler.extractContainerContent(archive);
        List<DSSDocument> expected = new SecureContainerHandler().extractContainerContent(archive);
        assertThat(extracted).hasSameSizeAs(expected);
        for (int i = 0; i < expected.size(); i++) {
            assertThat(extracted.get(i)).isExactlyInstanceOf(ContainerEntryDocument.class);
            assertThat(extracted.get(i).getName()).isEqualTo(expected.get(i).getName());
            assertThat(extracted.get(i).getMimeType()).isEqualTo(expected.get(i).getMimeType());
            assertThat(content(extracted.get(i))).isEqualTo(content(expected.get(i)));
            assertThat(((ContainerEntryDocument) extracted.get(i)).getZipEntry()).usingRecursiveComparison()
                    .isEqualTo(((ContainerEntryDocument) expected.get(i)).getZipEntry());
        }
        assertThat(logAppender.list).filteredOn(event -> event.getLevel().isGreaterOrEqual(Level.INFO)).isEmpty();
    }

    private void assertExtractedAsAlphaAndGammaWithoutZip64(DSSDocument zip64Archive) {
        DSSDocument withoutZip64 = inMemory(alphaAndGamma());

        assertThat(handler.extractEntryNames(zip64Archive)).containsExactly("alpha.txt", "gamma.txt");
        assertThat(handler.extractContainerContent(zip64Archive)).extracting(StrictZipContainerHandlerTest::content)
                .containsExactly(ALPHA_CONTENT, GAMMA_CONTENT);
        assertThat(handler.extractContainerContent(withoutZip64)).extracting(StrictZipContainerHandlerTest::content)
                .containsExactly(ALPHA_CONTENT, GAMMA_CONTENT);
        assertExtractedAsSecureContainerHandlerExtractsIt(zip64Archive);
    }

    private static void assertRefusedByBothOperations(ZipContainerHandler handler, DSSDocument archive, String description) {
        assertThatThrownBy(() -> handler.extractEntryNames(archive))
                .isExactlyInstanceOf(DSSException.class)
                .hasMessage(REFUSAL_PREFIX + description);
        assertThatThrownBy(() -> handler.extractContainerContent(archive))
                .isExactlyInstanceOf(DSSException.class)
                .hasMessage(REFUSAL_PREFIX + description);
    }

    private static void assertRefusedByEveryOperation(StrictZipContainerHandler handler, byte[] archive,
                                                      String description) {
        assertRefusedByBothOperations(handler, inMemory(archive), description);
        assertRefusedByTheScanInBothForms(handler, archive, description);
    }

    private static void assertRefusedWithoutTheDssExtraction(StrictZipContainerHandler handler, byte[] archive,
                                                             String description) {
        assertRefusedByTheScanInBothForms(handler, archive, description);
        assertRefusedByTheScan(() -> handler.extractEntryNames(inMemory(archive)), description);
    }

    private static void assertAccepted(StrictZipContainerHandler handler, byte[] archive, String entryName) {
        assertThat(handler.scanArchive(inMemory(archive)).entries()).extracting(ZipStructure.Entry::name)
                .containsExactly(entryName);
        assertThat(handler.scanArchive(new ArrayByteSequence(archive)).entries()).extracting(ZipStructure.Entry::name)
                .containsExactly(entryName);
        assertThat(handler.extractEntryNames(inMemory(archive))).containsExactly(entryName);
    }

    private static void assertRefusedByContentExtractionOnly(ZipContainerHandler handler, DSSDocument archive,
                                                             String description, List<String> listedNames) {
        assertThatThrownBy(() -> handler.extractContainerContent(archive))
                .isExactlyInstanceOf(DSSException.class)
                .hasMessage(REFUSAL_PREFIX + description);
        assertThat(handler.extractEntryNames(archive)).isEqualTo(listedNames);
    }

    private static void assertRefusedByTheScan(ThrowingCallable scan, String description) {
        assertThatThrownBy(scan)
                .isExactlyInstanceOf(DSSException.class)
                .hasMessage(REFUSAL_PREFIX + description);
    }

    private static void assertRefusedByTheScanInBothForms(StrictZipContainerHandler handler, byte[] archive,
                                                          String description) {
        assertRefusedByTheScan(() -> handler.scanArchive(inMemory(archive)), description);
        assertRefusedByTheScan(() -> handler.scanArchive(new ArrayByteSequence(archive)), description);
    }

    private void assertRefusedByARuleOfTheScanInEveryForm(byte[] archive, String description) {
        DSSDocument document = inMemory(archive);
        List<ThrowingCallable> scans = List.of(
                () -> handler.scanArchive(document),
                () -> handler.scanArchive(new ContainerEntryDocument(document)),
                () -> handler.scanArchive(new ArrayByteSequence(archive)));

        for (ThrowingCallable scan : scans) {
            assertRefusedByTheScan(scan, description);
            assertThat(catchThrowable(scan).getCause())
                    .isExactlyInstanceOf(ZipException.class)
                    .hasMessage(description);
        }
    }

    private void assertRefusedByTheScanAndTheHandlerWithTheSameDescription(byte[] archive, String description) {
        DSSDocument document = new InMemoryDocument(archive, "container.zip");

        assertThatThrownBy(() -> StrictZipScan.scan(new ArrayByteSequence(archive), BASELINE_SCAN_LIMITS))
                .isExactlyInstanceOf(ZipException.class)
                .hasMessage(description);
        assertRefusedByBothOperations(handler, document, description);
        assertThat(catchThrowable(() -> handler.extractEntryNames(document)).getCause())
                .isExactlyInstanceOf(ZipException.class)
                .hasMessage(description);
        assertThat(catchThrowable(() -> handler.extractContainerContent(document)).getCause())
                .isExactlyInstanceOf(ZipException.class)
                .hasMessage(description);
    }

    private static DSSDocument unreadableContainerEntryDocument(String name) {
        DSSDocument unreadable = new InMemoryDocument(new byte[0], name) {
            @Override
            public InputStream openStream() {
                return new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new IOException("stream failed");
                    }
                };
            }
        };
        return new ContainerEntryDocument(unreadable);
    }

    private static StrictZipContainerHandler handlerDelegatingTo(ZipContainerHandler delegate) {
        return new StrictZipContainerHandler(new TestProperties()) {
            @Override
            ZipContainerHandler newSecureContainerHandler() {
                return delegate;
            }
        };
    }

    private static StrictZipContainerHandler handlerFailingWhenADelegateIsRequested() {
        return new StrictZipContainerHandler(new TestProperties()) {
            @Override
            ZipContainerHandler newSecureContainerHandler() {
                throw new AssertionError("the DSS extraction was reached");
            }
        };
    }

    private static List<BrokenLimit> brokenLimits() {
        return List.of(
                new BrokenLimit("maxAllowedEntries", properties -> properties.maxAllowedEntries = 0,
                        "maxAllowedEntries must be positive"),
                new BrokenLimit("maxAllowedEntries", properties -> properties.maxAllowedEntries = -1,
                        "maxAllowedEntries must be positive"),
                new BrokenLimit("archiveThreshold", properties -> properties.archiveThreshold = -1,
                        "archiveThreshold must not be negative"),
                new BrokenLimit("maxArchiveCompressionRatio", properties -> properties.maxArchiveCompressionRatio = 0,
                        "maxArchiveCompressionRatio must be positive"),
                new BrokenLimit("maxArchiveCompressionRatio", properties -> properties.maxArchiveCompressionRatio = -1,
                        "maxArchiveCompressionRatio must be positive"),
                new BrokenLimit("maxArchiveCompressionRatio",
                        properties -> properties.maxArchiveCompressionRatio = LARGEST_ARCHIVE_COMPRESSION_RATIO + 1,
                        "maxArchiveCompressionRatio must not be above 4294967298"),
                new BrokenLimit("archiveDecompressionLimit", properties -> properties.archiveDecompressionLimit = 0,
                        "archiveDecompressionLimit must be positive"),
                new BrokenLimit("archiveDecompressionLimit", properties -> properties.archiveDecompressionLimit = -1,
                        "archiveDecompressionLimit must be positive"),
                new BrokenLimit("entryThreshold", properties -> properties.entryThreshold = -1,
                        "entryThreshold must not be negative"),
                new BrokenLimit("maxEntryCompressionRatio", properties -> properties.maxEntryCompressionRatio = 0,
                        "maxEntryCompressionRatio must be positive"),
                new BrokenLimit("maxEntryCompressionRatio", properties -> properties.maxEntryCompressionRatio = -1,
                        "maxEntryCompressionRatio must be positive"),
                new BrokenLimit("entryDecompressionLimit", properties -> properties.entryDecompressionLimit = 0,
                        "entryDecompressionLimit must be positive"),
                new BrokenLimit("entryDecompressionLimit", properties -> properties.entryDecompressionLimit = -1,
                        "entryDecompressionLimit must be positive"),
                new BrokenLimit("entryDecompressionLimit",
                        properties -> properties.entryDecompressionLimit = Integer.MAX_VALUE - 7L,
                        "entryDecompressionLimit must not be above 2147483639"));
    }

    private static StrictZipContainerHandler handlerWith(Consumer<TestProperties> adjustment) {
        TestProperties properties = new TestProperties();
        adjustment.accept(properties);
        return new StrictZipContainerHandler(properties);
    }

    private static StrictZipContainerHandler handlerWithOnlyTheEntryDecompressionLimit() {
        return handlerWith(properties -> {
            properties.archiveThreshold = Long.MAX_VALUE;
            properties.entryThreshold = 0;
            properties.maxEntryCompressionRatio = Long.MAX_VALUE;
        });
    }

    private static String messageThrownFor(BrokenLimit brokenLimit) {
        return catchThrowable(() -> handlerWith(brokenLimit.adjustment())).getMessage();
    }

    private static List<DSSDocument> entriesInTheOrderReportSigningPassesThem() {
        ContainerEntryDocument mimetype = new ContainerEntryDocument(
                new InMemoryDocument(ascii("application/vnd.etsi.asic-e+zip"), "mimetype"));
        mimetype.getZipEntry().setCompressionMethod(ZipEntry.STORED);
        return List.of(
                mimetype,
                new InMemoryDocument(ascii("made-up report content"), "made-up-report.json"),
                new InMemoryDocument(ascii("made-up signature content"), "META-INF/made-up-signatures.xml"),
                new InMemoryDocument(ascii("made-up manifest content"), "META-INF/made-up-manifest.xml"));
    }

    private static TestZipBuilder alphaAndGamma() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("alpha.txt", ALPHA_CONTENT);
        zip.deflated("gamma.txt", GAMMA_CONTENT);
        return zip;
    }

    private static TestZipBuilder archiveWithRecognisableNames() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored(RECOGNISABLE_NAME, ALPHA_CONTENT);
        zip.deflated(OTHER_RECOGNISABLE_NAME, GAMMA_CONTENT);
        return zip;
    }

    private static byte[] archiveOfDeflatedZeros(int contentLength) {
        TestZipBuilder zip = new TestZipBuilder();
        zip.deflated("zeros.bin", new byte[contentLength]);
        return zip.build();
    }

    private static byte[] archiveOfDeflatedZerosPaddedTo(int contentLength, int archiveLength) {
        TestZipBuilder zip = new TestZipBuilder();
        zip.deflated("zeros.bin", new byte[contentLength]);
        zip.comment(ascii("x".repeat(archiveLength - zip.build().length)));
        return zip.build();
    }

    private static TestZipBuilder archiveWithEntries(int count) {
        TestZipBuilder zip = new TestZipBuilder();
        for (int i = 0; i < count; i++) {
            zip.stored("entry-" + i + ".txt", ALPHA_CONTENT);
        }
        return zip;
    }

    private static byte[] zipOutputStreamArchive() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            ZipEntry stored = new ZipEntry("alpha.txt");
            stored.setMethod(ZipEntry.STORED);
            stored.setSize(ALPHA_CONTENT.length);
            stored.setCompressedSize(ALPHA_CONTENT.length);
            CRC32 crc = new CRC32();
            crc.update(ALPHA_CONTENT);
            stored.setCrc(crc.getValue());
            zip.putNextEntry(stored);
            zip.write(ALPHA_CONTENT);
            zip.putNextEntry(new ZipEntry("gamma.txt"));
            zip.write(GAMMA_CONTENT);
            zip.putNextEntry(new ZipEntry("beta/"));
        }
        return bytes.toByteArray();
    }

    private static DSSDocument inMemory(TestZipBuilder zip) {
        return inMemory(zip.build());
    }

    private static DSSDocument inMemory(byte[] archive) {
        return new InMemoryDocument(archive, "container.zip");
    }

    private static byte[] content(DSSDocument document) {
        try (InputStream stream = document.openStream()) {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] gammaSizesInAZip64ExtraField() {
        return TestZipBuilder.zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH);
    }

    private static byte[] concat(byte[] first, byte[] second) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(first);
        out.writeBytes(second);
        return out.toByteArray();
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private record RefusedArchive(StrictZipContainerHandler handler, DSSDocument archive, String description,
                                  boolean refusedByTheScan) {
    }

    private record BrokenLimit(String setting, Consumer<TestProperties> adjustment, String message) {
    }

    static final class TestProperties implements StrictZipContainerHandlerProperties {

        int maxAllowedEntries = 1000;
        long archiveThreshold = 1_000_000;
        long maxArchiveCompressionRatio = 100;
        long archiveDecompressionLimit = Long.MAX_VALUE;
        long entryThreshold = Integer.MAX_VALUE - 8;
        long maxEntryCompressionRatio = 1;
        long entryDecompressionLimit = Integer.MAX_VALUE - 8;
        final Map<String, Integer> accessorCalls = new HashMap<>();

        @Override
        public int maxAllowedEntries() {
            accessorCalls.merge("maxAllowedEntries", 1, Integer::sum);
            return maxAllowedEntries;
        }

        @Override
        public long archiveThreshold() {
            accessorCalls.merge("archiveThreshold", 1, Integer::sum);
            return archiveThreshold;
        }

        @Override
        public long maxArchiveCompressionRatio() {
            accessorCalls.merge("maxArchiveCompressionRatio", 1, Integer::sum);
            return maxArchiveCompressionRatio;
        }

        @Override
        public long archiveDecompressionLimit() {
            accessorCalls.merge("archiveDecompressionLimit", 1, Integer::sum);
            return archiveDecompressionLimit;
        }

        @Override
        public long entryThreshold() {
            accessorCalls.merge("entryThreshold", 1, Integer::sum);
            return entryThreshold;
        }

        @Override
        public long maxEntryCompressionRatio() {
            accessorCalls.merge("maxEntryCompressionRatio", 1, Integer::sum);
            return maxEntryCompressionRatio;
        }

        @Override
        public long entryDecompressionLimit() {
            accessorCalls.merge("entryDecompressionLimit", 1, Integer::sum);
            return entryDecompressionLimit;
        }
    }

    private static final class StubHandler implements ZipContainerHandler {

        private final List<String> names;
        private final RuntimeException failure;

        private StubHandler(List<String> names) {
            this.names = names;
            this.failure = null;
        }

        private StubHandler(RuntimeException failure) {
            this.names = List.of();
            this.failure = failure;
        }

        @Override
        public List<String> extractEntryNames(DSSDocument zipArchive) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<DSSDocument> extractContainerContent(DSSDocument zipArchive) {
            throwFailureIfAny();
            return names.stream().<DSSDocument>map(name -> new InMemoryDocument(new byte[0], name)).toList();
        }

        @Override
        public DSSDocument createZipArchive(List<DSSDocument> containerEntries, Date creationTime, String zipComment) {
            throw new UnsupportedOperationException();
        }

        private void throwFailureIfAny() {
            if (failure != null) {
                throw failure;
            }
        }
    }
}
