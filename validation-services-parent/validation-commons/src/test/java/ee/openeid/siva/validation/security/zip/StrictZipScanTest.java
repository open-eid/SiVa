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

package ee.openeid.siva.validation.security.zip;

import ee.openeid.siva.validation.security.zip.TestZipBuilder.Entry;
import ee.openeid.siva.validation.util.ArrayByteSequence;
import ee.openeid.siva.validation.util.ByteSequence;
import ee.openeid.siva.validation.util.DelegatingByteSequence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.zip.ZipException;

import static ee.openeid.siva.validation.security.zip.TestZipBuilder.EXTRA_FIELD_ZIP64;
import static ee.openeid.siva.validation.security.zip.TestZipBuilder.FLAG_UTF8_NAME;
import static ee.openeid.siva.validation.security.zip.TestZipBuilder.METHOD_STORED;
import static ee.openeid.siva.validation.security.zip.TestZipBuilder.ZIP64_MARKER_16;
import static ee.openeid.siva.validation.security.zip.TestZipBuilder.ZIP64_MARKER_32;
import static ee.openeid.siva.validation.security.zip.TestZipBuilder.crc32;
import static ee.openeid.siva.validation.security.zip.TestZipBuilder.deflate;
import static ee.openeid.siva.validation.security.zip.TestZipBuilder.extraField;
import static ee.openeid.siva.validation.security.zip.TestZipBuilder.littleEndianInt;
import static ee.openeid.siva.validation.security.zip.TestZipBuilder.zip64ExtraField;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StrictZipScanTest {

    private static final int MAX_ENTRIES = 1000;
    private static final long MAX_UNCOMPRESSED_BYTES = 1_000_000;
    private static final ZipLimits DEFAULT_LIMITS = withoutEntrySizeLimit(MAX_ENTRIES, MAX_UNCOMPRESSED_BYTES);

    private static final int EXTRA_FIELD_UNICODE_PATH = 0x7075;
    private static final int EXTRA_FIELD_UNKNOWN = 0xCAFE;
    private static final int LOCAL_HEADER_LENGTH = 30;
    private static final int CENTRAL_RECORD_LENGTH = 46;
    private static final int END_RECORD_LENGTH = 22;
    private static final int ZIP64_LOCATOR_LENGTH = 20;
    private static final int ZIP64_END_RECORD_LENGTH = 56;
    private static final int DATA_DESCRIPTOR_FIELDS_LENGTH = 12;
    private static final int MAX_ARCHIVE_COMMENT_LENGTH = 0xFFFF;
    private static final int READ_BUFFER_LENGTH = 8192;

    private static final byte[] ALPHA_CONTENT = ascii("alpha content");
    private static final byte[] GAMMA_CONTENT = ascii("gamma content, gamma content, gamma content, gamma content");
    private static final List<String> ALPHA_AND_GAMMA = List.of("alpha.txt", "gamma.txt");
    private static final int ALPHA_NAME_LENGTH = "alpha.txt".length();
    private static final int GAMMA_NAME_LENGTH = "gamma.txt".length();
    private static final int GAMMA_COMPRESSED_LENGTH = deflate(GAMMA_CONTENT).length;
    private static final int ALPHA_DATA_OFFSET = LOCAL_HEADER_LENGTH + ALPHA_NAME_LENGTH;
    private static final int GAMMA_LOCAL_HEADER_OFFSET = ALPHA_DATA_OFFSET + ALPHA_CONTENT.length;
    private static final int GAMMA_DATA_OFFSET = GAMMA_LOCAL_HEADER_OFFSET + LOCAL_HEADER_LENGTH + GAMMA_NAME_LENGTH;
    private static final int GAMMA_DATA_END = GAMMA_DATA_OFFSET + GAMMA_COMPRESSED_LENGTH;
    private static final int ALPHA_CENTRAL_RECORD_LENGTH = CENTRAL_RECORD_LENGTH + ALPHA_NAME_LENGTH;
    private static final int GAMMA_CENTRAL_RECORD_LENGTH = CENTRAL_RECORD_LENGTH + GAMMA_NAME_LENGTH;
    private static final int END_RECORD_OFFSET = GAMMA_DATA_END + ALPHA_CENTRAL_RECORD_LENGTH + GAMMA_CENTRAL_RECORD_LENGTH;

    private final TestZipBuilder zip = new TestZipBuilder();
    private final Entry alpha = zip.stored("alpha.txt", ALPHA_CONTENT);
    private final Entry gamma = zip.deflated("gamma.txt", GAMMA_CONTENT);

    @Test
    void wellFormedArchiveYieldsEntryNamesInStoredOrder() throws IOException {
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("alpha.txt", ALPHA_CONTENT);
        archive.deflated("gamma.txt", GAMMA_CONTENT);
        archive.deflated("delta.txt", ascii("delta content"));
        archive.stored("empty-stored.txt", new byte[0]);
        archive.deflated("empty-deflated.txt", new byte[0]);
        archive.directory("beta/");

        assertThat(scan(archive.build())).containsExactly(
                "alpha.txt", "gamma.txt", "delta.txt", "empty-stored.txt", "empty-deflated.txt", "beta/");
    }

    @Test
    void emptyInputIsRefused() {
        assertRefused(new byte[0], "no end of central directory record");
    }

    @Test
    void inputOfTwentyOneBytesIsRefused() {
        assertRefused(Arrays.copyOf(new TestZipBuilder().build(), 21), "no end of central directory record");
    }

    @Test
    void bytesThatAreNotAnArchiveAreRefused() {
        assertRefused(ascii("plain text that only pretends to be a container, repeated: plain text"),
                "no end of central directory record");
    }

    @Test
    void truncatedArchiveIsRefused() {
        byte[] archive = zip.build();

        for (int length : new int[] {1, 30, archive.length / 2, archive.length - 22, archive.length - 1}) {
            assertRefused(Arrays.copyOf(archive, length), "no end of central directory record");
        }
    }

    @Test
    void archiveCommentReachingExactlyToTheEndIsAccepted() throws IOException {
        zip.comment(ascii("an archive comment"));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void byteAfterTheArchiveCommentIsRefused() {
        zip.comment(ascii("an archive comment")).bytesAfterEndRecord(new byte[] {'x'});

        assertRefused(zip, "end of central directory record and its comment do not reach exactly to the end of the archive");
    }

    @Test
    void byteAfterTheEndRecordIsRefused() {
        zip.bytesAfterEndRecord(new byte[] {0});

        assertRefused(zip, "end of central directory record and its comment do not reach exactly to the end of the archive");
    }

    @Test
    void commentLengthDeclaringMoreBytesThanExistIsRefused() {
        zip.comment(ascii("an archive comment")).endRecord().commentLength(19);

        assertRefused(zip, "end of central directory record and its comment do not reach exactly to the end of the archive");
    }

    @Test
    void lastEndRecordSignatureInTheCommentIsReadAsTheEndRecord() {
        byte[] emptyArchiveEndRecord = new TestZipBuilder().build();
        zip.comment(emptyArchiveEndRecord);

        assertRefused(zip, "no entries");
    }

    @Test
    void archiveCommentOfTheMaximumLengthIsAccepted() throws IOException {
        zip.comment(new byte[MAX_ARCHIVE_COMMENT_LENGTH]);

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void endRecordSignatureInFrontOfTheSearchWindowIsNotFound() {
        zip.bytesAfterEndRecord(new byte[MAX_ARCHIVE_COMMENT_LENGTH + 1]);

        assertRefused(zip, "no end of central directory record");
    }

    @Test
    void entryContentFormingAnEndRecordReachingTheEndOfTheArchiveIsAccepted() throws IOException {
        String name = "imitation.bin";
        int imitationOffset = LOCAL_HEADER_LENGTH + name.length();
        TestZipBuilder placeholder = new TestZipBuilder();
        placeholder.stored(name, endRecordDeclaringCommentLength(0));
        int bytesAfterImitation = placeholder.build().length - imitationOffset - END_RECORD_LENGTH;
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored(name, endRecordDeclaringCommentLength(bytesAfterImitation));

        assertThat(scan(archive.build())).containsExactly(name);
    }

    @Test
    void directoryOffsetAboveTheSignedIntRangeIsRefused() {
        zip.endRecord().directoryOffset(0x80000000L);

        assertRefused(zip, "central directory does not end where the end record starts");
    }

    @Test
    void localHeaderOffsetAboveTheSignedIntRangeIsRefused() {
        gamma.central().localHeaderOffset(0x80000000L);

        assertRefused(zip, "unaccounted bytes between entries");
    }

    @Test
    void compressedSizeAboveTheSignedIntRangeIsRefused() {
        gamma.compressedSize(0x80000000L);

        assertRefused(zip, "entry data runs into the central directory");
    }

    @Test
    void uncompressedSizeAboveTheSignedIntRangeIsRefused() {
        gamma.uncompressedSize(0x80000000L);

        assertRefused(zip, "declared uncompressed total size over the limit");
    }

    @Test
    void commentHoldingOnlyTheEndRecordSignatureIsAccepted() throws IOException {
        zip.comment(littleEndianInt(TestZipBuilder.END_RECORD_SIGNATURE));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void commentStartingWithTheEndRecordSignatureWithoutAConsistentLengthIsRefused() {
        zip.comment(concat(littleEndianInt(TestZipBuilder.END_RECORD_SIGNATURE), ascii("a comment of thirty bytes .....")));

        assertRefused(zip, "end of central directory record and its comment do not reach exactly to the end of the archive");
    }

    @Test
    void zip64EndRecordsBehindAnEndRecordWithoutAMarkerValueAreRefused() {
        zip.zip64EndRecord();
        zip.endRecord().realEntriesOnDisk().realTotalEntries().realDirectorySize().realDirectoryOffset();

        assertRefused(zip, "ZIP64 end records behind an end record without a marker value");
    }

    @Test
    void zip64MarkerInTheEntriesOnDiskFieldWithoutZip64EndRecordsIsRefused() {
        zip.endRecord().entriesOnDisk(ZIP64_MARKER_16);

        assertRefused(zip, "ZIP64 marker value in the end record without ZIP64 end records");
    }

    @Test
    void zip64MarkerInTheTotalEntriesFieldWithoutZip64EndRecordsIsRefused() {
        zip.endRecord().totalEntries(ZIP64_MARKER_16);

        assertRefused(zip, "ZIP64 marker value in the end record without ZIP64 end records");
    }

    @Test
    void zip64MarkerInTheDirectorySizeFieldWithoutZip64EndRecordsIsRefused() {
        zip.endRecord().directorySize(ZIP64_MARKER_32);

        assertRefused(zip, "ZIP64 marker value in the end record without ZIP64 end records");
    }

    @Test
    void zip64MarkerInTheDirectoryOffsetFieldWithoutZip64EndRecordsIsRefused() {
        zip.endRecord().directoryOffset(ZIP64_MARKER_32);

        assertRefused(zip, "ZIP64 marker value in the end record without ZIP64 end records");
    }

    @Test
    void zip64MarkerInAnEndRecordAtTheStartOfTheArchiveIsRefused() {
        TestZipBuilder endRecordOnly = new TestZipBuilder();
        endRecordOnly.endRecord().totalEntries(ZIP64_MARKER_16);

        assertRefused(endRecordOnly, "ZIP64 marker value in the end record without ZIP64 end records");
    }

    @Test
    void diskNumberOfAllOnesInTheEndRecordIsRefused() {
        zip.endRecord().diskNumber(ZIP64_MARKER_16);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void directoryDiskNumberOfAllOnesInTheEndRecordIsRefused() {
        zip.endRecord().directoryDiskNumber(ZIP64_MARKER_16);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void zip64EndRecordsBehindAnEndRecordHoldingOnlyMarkerValuesAreAccepted() throws IOException {
        zip.zip64EndRecord();

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void zip64ExtraFieldsInEveryCentralRecordTogetherWithZip64EndRecordsAreAccepted() throws IOException {
        alpha.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(ALPHA_CONTENT.length, ALPHA_CONTENT.length));
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));
        zip.zip64EndRecord();

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void moreEntriesThanTheClassicEndRecordCanCountAreAcceptedBehindZip64EndRecords() throws IOException {
        int entryCount = 70_000;
        TestZipBuilder archive = new TestZipBuilder();
        List<String> names = IntStream.range(0, entryCount).mapToObj(number -> "entry-" + number + ".txt").toList();
        names.forEach(name -> archive.stored(name, new byte[0]));
        archive.zip64EndRecord();

        assertThat(scan(archive.build(), entryCount, MAX_UNCOMPRESSED_BYTES)).isEqualTo(names);
    }

    @Test
    void zip64EndRecordsBehindAMarkerInTheEntriesOnDiskFieldOnlyAreAccepted() throws IOException {
        zip.zip64EndRecord();
        zip.endRecord().realTotalEntries().realDirectorySize().realDirectoryOffset();

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void zip64EndRecordsBehindAMarkerInTheTotalEntriesFieldOnlyAreAccepted() throws IOException {
        zip.zip64EndRecord();
        zip.endRecord().realEntriesOnDisk().realDirectorySize().realDirectoryOffset();

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void zip64EndRecordsBehindAMarkerInTheDirectorySizeFieldOnlyAreAccepted() throws IOException {
        zip.zip64EndRecord();
        zip.endRecord().realEntriesOnDisk().realTotalEntries().realDirectoryOffset();

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void zip64EndRecordsBehindAMarkerInTheDirectoryOffsetFieldOnlyAreAccepted() throws IOException {
        zip.zip64EndRecord();
        zip.endRecord().realEntriesOnDisk().realTotalEntries().realDirectorySize();

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1})
    void zip64LocatorDeclaringAtMostOneDiskIsAccepted(long totalDisks) throws IOException {
        zip.zip64EndRecord().totalDisks(totalDisks);

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void fileCommentHoldingTheZip64LocatorSignatureInFrontOfTheEndRecordIsRefused() {
        gamma.central().comment(concat(littleEndianInt(TestZipBuilder.ZIP64_LOCATOR_SIGNATURE), new byte[16]));

        assertRefused(zip, "ZIP64 end records behind an end record without a marker value");
    }

    @Test
    void realEntriesOnDiskFieldDifferingFromItsZip64ValueIsRefused() {
        zip.zip64EndRecord();
        zip.endRecord().entriesOnDisk(3);

        assertRefused(zip, "end record field differs from its ZIP64 value");
    }

    @Test
    void realTotalEntriesFieldDifferingFromItsZip64ValueIsRefused() {
        zip.zip64EndRecord();
        zip.endRecord().totalEntries(3);

        assertRefused(zip, "end record field differs from its ZIP64 value");
    }

    @Test
    void realDirectorySizeFieldDifferingFromItsZip64ValueIsRefused() {
        zip.zip64EndRecord();
        zip.endRecord().directorySize(1);

        assertRefused(zip, "end record field differs from its ZIP64 value");
    }

    @Test
    void realDirectoryOffsetFieldDifferingFromItsZip64ValueIsRefused() {
        zip.zip64EndRecord();
        zip.endRecord().directoryOffset(1);

        assertRefused(zip, "end record field differs from its ZIP64 value");
    }

    @Test
    void zip64EntryCountOneTooHighIsRefused() {
        zip.zip64EndRecord().entriesOnDisk(3).totalEntries(3);

        assertRefused(zip, "fewer central directory records than declared");
    }

    @Test
    void zip64EntryCountOneTooLowIsRefused() {
        zip.zip64EndRecord().entriesOnDisk(1).totalEntries(1);

        assertRefused(zip, "central directory holds bytes beyond the declared records");
    }

    @Test
    void wrongZip64DirectorySizeIsRefused() {
        zip.zip64EndRecord().directorySize(1);

        assertRefused(zip, "central directory does not end where the ZIP64 end record starts");
    }

    @Test
    void wrongZip64DirectoryOffsetIsRefused() {
        zip.zip64EndRecord().directoryOffset(1);

        assertRefused(zip, "central directory does not end where the ZIP64 end record starts");
    }

    @Test
    void zip64DirectoryOffsetWithTheTopBitSetIsRefused() {
        long directoryEnd = zip.build().length - END_RECORD_LENGTH;
        zip.zip64EndRecord().directoryOffset(-1).directorySize(directoryEnd + 1);

        assertRefused(zip, "ZIP64 end record value with the top bit set");
    }

    @Test
    void zip64DirectorySizeWithTheTopBitSetIsRefused() {
        zip.zip64EndRecord().directorySize(Long.MIN_VALUE);

        assertRefused(zip, "ZIP64 end record value with the top bit set");
    }

    @Test
    void differingZip64EntryCountsAreRefused() {
        zip.zip64EndRecord().entriesOnDisk(1);

        assertRefused(zip, "entry counts in the end record differ");
    }

    @Test
    void zip64EntryCountWithTheTopBitSetIsRefused() {
        zip.zip64EndRecord().entriesOnDisk(Long.MIN_VALUE).totalEntries(Long.MIN_VALUE);

        assertRefused(zip.build(), Integer.MAX_VALUE, MAX_UNCOMPRESSED_BYTES,
                "ZIP64 end record value with the top bit set");
    }

    @Test
    void zip64EndRecordDeclaringZeroEntriesIsRefused() {
        TestZipBuilder empty = new TestZipBuilder();
        empty.zip64EndRecord();

        assertRefused(empty, "no entries");
    }

    @Test
    void zip64EntryCountAboveTheLimitIsRefused() {
        zip.zip64EndRecord();

        assertRefused(zip.build(), 1, MAX_UNCOMPRESSED_BYTES, "more entries than allowed");
    }

    @Test
    void zip64EntryCountAboveTheIntRangeIsRefused() {
        zip.zip64EndRecord().entriesOnDisk(1L << 40).totalEntries(1L << 40);

        assertRefused(zip.build(), Integer.MAX_VALUE, MAX_UNCOMPRESSED_BYTES, "more entries than allowed");
    }

    @Test
    void zip64EntryCountTooLargeForTheCentralDirectoryIsRefusedBeforeTheRecordsAreRead() {
        zip.zip64EndRecord().entriesOnDisk(Integer.MAX_VALUE).totalEntries(Integer.MAX_VALUE);

        assertRefused(zip.build(), Integer.MAX_VALUE, MAX_UNCOMPRESSED_BYTES,
                "fewer central directory records than declared");
    }

    @Test
    void zip64LocatorPointingAtBytesWithoutTheZip64EndRecordSignatureIsRefused() {
        zip.zip64EndRecord().locatorOffset(0);

        assertRefused(zip, "ZIP64 locator does not point to a ZIP64 end record");
    }

    @Test
    void zip64LocatorPointingPastTheEndOfTheArchiveIsRefused() {
        zip.zip64EndRecord().locatorOffset(1_000_000);

        assertRefused(zip, "ZIP64 locator does not point to a ZIP64 end record");
    }

    @Test
    void zip64LocatorOffsetWithTheTopBitSetIsRefused() {
        zip.zip64EndRecord().locatorOffset(Long.MIN_VALUE);

        assertRefused(zip, "ZIP64 locator does not point to a ZIP64 end record");
    }

    @Test
    void bytesBetweenTheCentralDirectoryAndTheZip64EndRecordAreRefused() {
        zip.zip64EndRecord();
        zip.bytesBeforeZip64EndRecord(new byte[] {0});

        assertRefused(zip, "central directory does not end where the ZIP64 end record starts");
    }

    @Test
    void bytesBetweenTheZip64EndRecordAndItsLocatorAreRefused() {
        zip.zip64EndRecord();
        zip.bytesBeforeZip64Locator(new byte[] {0});

        assertRefused(zip, "ZIP64 end record does not end where its locator starts");
    }

    @Test
    void bytesBetweenTheZip64LocatorAndTheEndRecordAreRefused() {
        zip.zip64EndRecord();
        zip.bytesBeforeEndRecord(new byte[] {0});

        assertRefused(zip, "ZIP64 marker value in the end record without ZIP64 end records");
    }

    @Test
    void zip64EndRecordWithAnExtensibleDataAreaIsRefused() {
        zip.zip64EndRecord().recordSize(44 + 8).extensibleData(new byte[8]);

        assertRefused(zip, "ZIP64 end record does not have its fixed length");
    }

    @Test
    void zip64EndRecordSizeFieldBelowTheFixedLengthIsRefused() {
        zip.zip64EndRecord().recordSize(43);

        assertRefused(zip, "ZIP64 end record does not have its fixed length");
    }

    @Test
    void nonZeroDiskNumberInTheZip64EndRecordIsRefused() {
        zip.zip64EndRecord().diskNumber(1);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void nonZeroDirectoryDiskNumberInTheZip64EndRecordIsRefused() {
        zip.zip64EndRecord().directoryDiskNumber(1);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void nonZeroDiskNumberInTheZip64LocatorIsRefused() {
        zip.zip64EndRecord().locatorDiskNumber(1);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void zip64LocatorDeclaringTwoDisksIsRefused() {
        zip.zip64EndRecord().totalDisks(2);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void nonZeroDiskNumberInTheEndRecordIsRefused() {
        zip.endRecord().diskNumber(1);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void nonZeroDirectoryDiskNumberInTheEndRecordIsRefused() {
        zip.endRecord().directoryDiskNumber(1);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void differingEntryCountsInTheEndRecordAreRefused() {
        zip.endRecord().entriesOnDisk(1);

        assertRefused(zip, "entry counts in the end record differ");
    }

    @Test
    void archiveWithZeroEntriesIsRefused() {
        assertRefused(new TestZipBuilder(), "no entries");
    }

    @Test
    void archiveWithZeroEntriesIsRefusedForThatUnderAnEntryLimitOfZero() {
        assertRefused(new TestZipBuilder().build(), 0, MAX_UNCOMPRESSED_BYTES, "no entries");
    }

    @Test
    void entryCountAboveTheLimitIsRefused() {
        assertRefused(zip.build(), 1, MAX_UNCOMPRESSED_BYTES, "more entries than allowed");
    }

    @Test
    void entryCountAtTheLimitIsAccepted() throws IOException {
        assertThat(scan(zip.build(), 2, MAX_UNCOMPRESSED_BYTES)).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void bytesBetweenTheCentralDirectoryAndTheEndRecordAreRefused() {
        zip.bytesBeforeEndRecord(new byte[] {0});

        assertRefused(zip, "central directory does not end where the end record starts");
    }

    @Test
    void directoryOffsetPointingOutsideTheArchiveIsRefused() {
        zip.endRecord().directoryOffset(1_000_000);

        assertRefused(zip, "central directory does not end where the end record starts");
    }

    @Test
    void directorySizeReachingOutsideTheArchiveIsRefused() {
        zip.endRecord().directorySize(1_000_000);

        assertRefused(zip, "central directory does not end where the end record starts");
    }

    @Test
    void endRecordDeclaringMoreRecordsThanPresentIsRefused() {
        zip.endRecord().entriesOnDisk(3).totalEntries(3);

        assertRefused(zip, "fewer central directory records than declared");
    }

    @Test
    void centralRecordSignatureWithoutRoomForARecordInTheCentralDirectoryIsRefused() {
        zip.bytesInsideCentralDirectory(concat(littleEndianInt(TestZipBuilder.CENTRAL_RECORD_SIGNATURE), new byte[30]));
        zip.endRecord().entriesOnDisk(3).totalEntries(3);

        assertRefused(zip, "fewer central directory records than declared");
    }

    @Test
    void declaredRecordsExactlyFillingTheCentralDirectoryAreRead() {
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("alpha.txt", ALPHA_CONTENT).name(new byte[0]);

        assertRefused(archive, "empty entry name");
    }

    @Test
    void centralRecordWithoutItsSignatureIsRefused() {
        gamma.central().signature(0x12345678);

        assertRefused(zip, "fewer central directory records than declared");
    }

    @Test
    void bytesAfterTheLastCentralRecordAreRefused() {
        zip.bytesInsideCentralDirectory(new byte[5]);

        assertRefused(zip, "central directory holds bytes beyond the declared records");
    }

    @Test
    void fewerThanFourBytesAfterTheLastCentralRecordAreRefused() {
        zip.bytesInsideCentralDirectory(new byte[] {0x50, 0x4b});

        assertRefused(zip, "central directory holds bytes beyond the declared records");
    }

    @Test
    void centralDirectoryDigitalSignatureIsRefused() {
        zip.bytesInsideCentralDirectory(concat(littleEndianInt(0x05054b50), new byte[2]));

        assertRefused(zip, "central directory digital signature");
    }

    @Test
    void centralRecordNameRunningPastTheCentralDirectoryIsRefused() {
        gamma.central().nameLength(GAMMA_NAME_LENGTH + 1);

        assertRefused(zip, "central directory record runs past the central directory");
    }

    @Test
    void centralRecordExtraFieldRunningPastTheCentralDirectoryIsRefused() {
        gamma.central().extraLength(1);

        assertRefused(zip, "central directory record runs past the central directory");
    }

    @Test
    void centralRecordCommentRunningPastTheCentralDirectoryIsRefused() {
        gamma.central().commentLength(1);

        assertRefused(zip, "central directory record runs past the central directory");
    }

    @Test
    void encryptedEntryIsRefused() {
        gamma.flags(0x0001);

        assertRefused(zip, "unsupported general purpose flag");
    }

    @ParameterizedTest
    @ValueSource(ints = {0x0010, 0x0020, 0x0040, 0x0080, 0x0100, 0x0200, 0x0400, 0x1000, 0x2000, 0x4000, 0x8000})
    void flagOutsideTheAcceptedSetIsRefused(int flag) {
        gamma.flags(flag);

        assertRefused(zip, "unsupported general purpose flag");
    }

    @Test
    void flagBitsOneTwoAndElevenAreAccepted() throws IOException {
        gamma.flags(0x0002 | 0x0004 | FLAG_UTF8_NAME);

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 7, 9, 12})
    void compressionMethodOtherThanStoredOrDeflatedIsRefused(int method) {
        gamma.method(method);

        assertRefused(zip, "unsupported compression method");
    }

    @Test
    void storedEntryWithADataDescriptorIsRefused() {
        alpha.dataDescriptor(true);

        assertRefused(zip, "stored entry with a data descriptor");
    }

    @Test
    void storedEntryWithDifferingSizesIsRefused() {
        alpha.compressedSize(ALPHA_CONTENT.length + 1);

        assertRefused(zip, "stored entry with differing compressed and uncompressed sizes");
    }

    @Test
    void centralExtraFieldRunningPastTheExtraAreaIsRefused() {
        gamma.central().extra(Arrays.copyOf(extraField(EXTRA_FIELD_UNKNOWN, new byte[8]), 6));

        assertRefused(zip, "malformed extra field");
    }

    @Test
    void centralExtraFieldWithFewerThanFourTrailingBytesIsRefused() {
        gamma.central().extra(concat(extraField(EXTRA_FIELD_UNKNOWN, new byte[1]), new byte[] {1, 2}));

        assertRefused(zip, "malformed extra field");
    }

    @Test
    void centralExtraAreaEndingInTwoBytesOfAHeaderIdIsRefused() {
        gamma.central().extra(concat(extraField(EXTRA_FIELD_UNKNOWN, new byte[1]), new byte[] {0x75, 0x70}));

        assertRefused(zip, "malformed extra field");
    }

    @Test
    void zip64ExtraFieldInACentralRecordWithoutAMarkerValueIsRefused() {
        gamma.central().extra(extraField(EXTRA_FIELD_ZIP64, new byte[8]));

        assertRefused(zip, "ZIP64 extra field without a marker value in its header");
    }

    @Test
    void unicodePathExtraFieldInTheCentralRecordIsRefused() {
        gamma.central().extra(extraField(EXTRA_FIELD_UNICODE_PATH, ascii("other.txt")));

        assertRefused(zip, "Unicode path extra field");
    }

    @Test
    void zip64MarkerInTheCentralCompressedSizeWithoutAZip64ExtraFieldIsRefused() {
        gamma.central().compressedSize(ZIP64_MARKER_32);

        assertRefused(zip, "ZIP64 marker value without a ZIP64 extra field");
    }

    @Test
    void zip64MarkerInTheCentralUncompressedSizeWithoutAZip64ExtraFieldIsRefused() {
        gamma.central().uncompressedSize(ZIP64_MARKER_32);

        assertRefused(zip, "ZIP64 marker value without a ZIP64 extra field");
    }

    @Test
    void zip64MarkerInTheCentralLocalHeaderOffsetWithoutAZip64ExtraFieldIsRefused() {
        gamma.central().localHeaderOffset(ZIP64_MARKER_32);

        assertRefused(zip, "ZIP64 marker value without a ZIP64 extra field");
    }

    @Test
    void diskNumberOfAllOnesInACentralRecordIsRefused() {
        gamma.central().diskNumber(ZIP64_MARKER_16);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void centralRecordsWithBothSizesInAZip64ExtraFieldAreAccepted() throws IOException {
        alpha.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(ALPHA_CONTENT.length, ALPHA_CONTENT.length));
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void centralRecordWithOnlyTheUncompressedSizeInAZip64ExtraFieldIsAccepted() throws IOException {
        gamma.central().uncompressedSize(ZIP64_MARKER_32).extra(zip64ExtraField(GAMMA_CONTENT.length));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void centralRecordWithOnlyTheCompressedSizeInAZip64ExtraFieldIsAccepted() throws IOException {
        gamma.central().compressedSize(ZIP64_MARKER_32).extra(zip64ExtraField(GAMMA_COMPRESSED_LENGTH));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void centralRecordWithOnlyTheLocalHeaderOffsetInAZip64ExtraFieldIsAccepted() throws IOException {
        gamma.central().localHeaderOffset(ZIP64_MARKER_32).extra(zip64ExtraField(GAMMA_LOCAL_HEADER_OFFSET));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void centralRecordWithAllThreeValuesInAZip64ExtraFieldIsAccepted() throws IOException {
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .localHeaderOffset(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH, GAMMA_LOCAL_HEADER_OFFSET));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void zip64ExtraFieldBehindAnUnknownExtraFieldInACentralRecordIsAccepted() throws IOException {
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(concat(extraField(EXTRA_FIELD_UNKNOWN, ascii("central")),
                        zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH)));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dataDescriptorEntryWithAZip64ExtraFieldOnlyInItsCentralRecordIsAccepted(boolean withSignature) throws IOException {
        gamma.dataDescriptor(withSignature);
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @ParameterizedTest
    @ValueSource(longs = {0xFFFFFFFFL, 0x1000003E8L, 0xFFFFFFFFFFFFFFFFL})
    void uncompressedSizeOfAllOnesOrMoreInACentralZip64ExtraFieldIsRefused(long size) {
        gamma.central().uncompressedSize(ZIP64_MARKER_32).extra(zip64ExtraField(size));

        assertRefused(zip.build(), MAX_ENTRIES, Long.MAX_VALUE, "entry size of 0xFFFFFFFF or more");
    }

    @ParameterizedTest
    @ValueSource(longs = {0xFFFFFFFFL, 0x1000003E8L, 0xFFFFFFFFFFFFFFFFL})
    void compressedSizeOfAllOnesOrMoreInACentralZip64ExtraFieldIsRefused(long compressedSize) {
        gamma.central().compressedSize(ZIP64_MARKER_32).extra(zip64ExtraField(compressedSize));

        assertRefused(zip.build(), MAX_ENTRIES, Long.MAX_VALUE, "entry size of 0xFFFFFFFF or more");
    }

    @ParameterizedTest
    @ValueSource(longs = {0xFFFFFFFFL, 0x1000003E8L, 0xFFFFFFFFFFFFFFFFL})
    void uncompressedSizeOfAllOnesOrMoreInTheZip64ExtraFieldOfBothHeadersIsRefused(long size) {
        gamma.uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(size, GAMMA_COMPRESSED_LENGTH));

        assertRefused(zip.build(), MAX_ENTRIES, Long.MAX_VALUE, "entry size of 0xFFFFFFFF or more");
    }

    @ParameterizedTest
    @ValueSource(longs = {0xFFFFFFFFL, 0x1000003E8L, 0xFFFFFFFFFFFFFFFFL})
    void compressedSizeOfAllOnesOrMoreInTheZip64ExtraFieldOfBothHeadersIsRefused(long compressedSize) {
        gamma.uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, compressedSize));

        assertRefused(zip.build(), MAX_ENTRIES, Long.MAX_VALUE, "entry size of 0xFFFFFFFF or more");
    }

    @Test
    void declaredUncompressedSizeInZip64ExtraFieldsOverTheLimitIsRefused() {
        alpha.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(ALPHA_CONTENT.length, ALPHA_CONTENT.length));
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));
        long declaredTotal = ALPHA_CONTENT.length + GAMMA_CONTENT.length;

        assertRefused(zip.build(), MAX_ENTRIES, declaredTotal - 1, "declared uncompressed total size over the limit");
    }

    @Test
    void declaredUncompressedSizeInZip64ExtraFieldsAtTheLimitIsAccepted() throws IOException {
        alpha.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(ALPHA_CONTENT.length, ALPHA_CONTENT.length));
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));
        long declaredTotal = ALPHA_CONTENT.length + GAMMA_CONTENT.length;

        assertThat(scan(zip.build(), MAX_ENTRIES, declaredTotal)).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void zip64ExtraFieldRepeatingTheRealValuesOfACentralRecordIsRefused() {
        gamma.central().extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));

        assertRefused(zip, "ZIP64 extra field without a marker value in its header");
    }

    @Test
    void zip64ExtraFieldConflictingWithTheRealValuesOfACentralRecordIsRefused() {
        gamma.central().extra(zip64ExtraField(GAMMA_CONTENT.length + 1, GAMMA_COMPRESSED_LENGTH + 1));

        assertRefused(zip, "ZIP64 extra field without a marker value in its header");
    }

    @Test
    void centralZip64ExtraFieldLongerThanPrescribedIsRefused() {
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .localHeaderOffset(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH, GAMMA_LOCAL_HEADER_OFFSET, 0));

        assertRefused(zip, "ZIP64 extra field does not hold exactly the prescribed values");
    }

    @Test
    void centralZip64ExtraFieldShorterThanPrescribedIsRefused() {
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length));

        assertRefused(zip, "ZIP64 extra field does not hold exactly the prescribed values");
    }

    @Test
    void twoZip64ExtraFieldsInACentralRecordAreRefused() {
        gamma.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(concat(zip64ExtraField(GAMMA_CONTENT.length), zip64ExtraField(GAMMA_COMPRESSED_LENGTH)));

        assertRefused(zip, "more than one ZIP64 extra field");
    }

    @Test
    void zip64LocalHeaderOffsetWithTheTopBitSetIsRefused() {
        gamma.central().localHeaderOffset(ZIP64_MARKER_32).extra(zip64ExtraField(0x8000000000000000L));

        assertRefused(zip, "no local header at the offset in the central directory record");
    }

    @Test
    void storedEntryWithDifferingSizesInAZip64ExtraFieldIsRefused() {
        alpha.central().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(ALPHA_CONTENT.length, ALPHA_CONTENT.length + 1));

        assertRefused(zip, "stored entry with differing compressed and uncompressed sizes");
    }

    @Test
    void nonZeroDiskNumberInACentralRecordIsRefused() {
        gamma.central().diskNumber(1);

        assertRefused(zip, "multi-volume archive");
    }

    @Test
    void emptyEntryNameIsRefused() {
        gamma.name(new byte[0]);

        assertRefused(zip, "empty entry name");
    }

    @Test
    void nulByteInAnEntryNameIsRefused() {
        gamma.name(new byte[] {'g', 'a', 0, 'm', 'a'});

        assertRefused(zip, "NUL byte in entry name");
    }

    @Test
    void entryNameThatIsNotValidUtf8IsRefused() {
        gamma.name(new byte[] {'g', (byte) 0xC3, '(', '.', 't', 'x', 't'}).flags(FLAG_UTF8_NAME);

        assertRefused(zip, "entry name is not valid UTF-8");
    }

    @Test
    void entryNameThatIsNotValidUtf8IsRefusedForThatWithoutTheUtf8Flag() {
        gamma.name(new byte[] {'g', (byte) 0xE4, '.', 't', 'x', 't'});

        assertRefused(zip, "entry name is not valid UTF-8");
    }

    @Test
    void entryNamesThatArePathsAreAccepted() throws IOException {
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("/absolute.txt", ALPHA_CONTENT);
        archive.stored("back\\slash.txt", ALPHA_CONTENT);
        archive.stored("../parent.txt", ALPHA_CONTENT);

        assertThat(scan(archive.build())).containsExactly("/absolute.txt", "back\\slash.txt", "../parent.txt");
    }

    @Test
    void nonAsciiEntryNameWithoutTheUtf8FlagIsRefused() {
        gamma.name(utf8("gämma.txt"));

        assertRefused(zip, "non-ASCII entry name without the UTF-8 flag");
    }

    @Test
    void nonAsciiEntryNameWithTheUtf8FlagIsAccepted() throws IOException {
        gamma.name(utf8("gämma.txt")).flags(FLAG_UTF8_NAME);

        assertThat(scan(zip.build())).containsExactly("alpha.txt", "gämma.txt");
    }

    @Test
    void asciiEntryNameIsAcceptedWithAndWithoutTheUtf8Flag() throws IOException {
        alpha.flags(FLAG_UTF8_NAME);

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void directoryEntryWithContentIsRefused() {
        zip.stored("beta/", ascii("content"));

        assertRefused(zip, "directory entry with content");
    }

    @Test
    void duplicateEntryNamesAreRefused() {
        zip.deflated("alpha.txt", ascii("other content"));

        assertRefused(zip, "duplicate entry name");
    }

    @Test
    void entryNamesDifferingOnlyInCaseAreAccepted() throws IOException {
        zip.deflated("ALPHA.txt", ascii("other content"));

        assertThat(scan(zip.build())).containsExactly("alpha.txt", "gamma.txt", "ALPHA.txt");
    }

    @Test
    void declaredUncompressedSizeOfAllEntriesOverTheLimitIsRefused() {
        long declaredTotal = ALPHA_CONTENT.length + GAMMA_CONTENT.length;

        assertRefused(zip.build(), MAX_ENTRIES, declaredTotal - 1, "declared uncompressed total size over the limit");
    }

    @Test
    void declaredUncompressedSizeAtTheLimitIsAccepted() throws IOException {
        long declaredTotal = ALPHA_CONTENT.length + GAMMA_CONTENT.length;

        assertThat(scan(zip.build(), MAX_ENTRIES, declaredTotal)).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void storedEntryAloneOverTheLimitIsRefused() {
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("alpha.txt", ALPHA_CONTENT);
        archive.deflated("empty.txt", new byte[0]);

        assertRefused(archive.build(), MAX_ENTRIES, ALPHA_CONTENT.length - 1, "declared uncompressed total size over the limit");
    }

    @Test
    void scanWithoutLimitsIsACallerError() {
        ByteSequence sequence = new ArrayByteSequence(zip.build());
        ByteSequence notAnArchive = new ArrayByteSequence(new byte[0]);

        assertThatThrownBy(() -> StrictZipScan.scan(sequence, null))
                .isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> StrictZipScan.scan(notAnArchive, null))
                .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void archiveLimitOfZeroRefusesAnArchiveWithContent() {
        ZipLimits limits = new ZipLimits(MAX_ENTRIES, archiveSize -> 0, compressedSize -> Long.MAX_VALUE);

        assertRefused(zip.build(), limits, "declared uncompressed total size over the limit");
    }

    @Test
    void recordRuleOfALaterRecordIsReportedBeforeTheSizeLimitOfAnEarlierOne() {
        gamma.method(12);
        ZipLimits limits = new ZipLimits(MAX_ENTRIES, archiveSize -> -1, compressedSize -> -1);

        assertRefused(zip.build(), limits, "unsupported compression method");
    }

    @Test
    void declaredTotalAtTheResultOfTheArchiveFunctionIsAccepted() throws IOException {
        byte[] archive = zip.build();
        long declaredTotal = ALPHA_CONTENT.length + GAMMA_CONTENT.length;

        assertThat(scanStructure(archive, limitingTheArchiveOfLength(archive.length, declaredTotal)).entries())
                .extracting(ZipStructure.Entry::name)
                .isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void declaredTotalOneByteAboveTheResultOfTheArchiveFunctionIsRefused() {
        byte[] archive = zip.build();
        long declaredTotal = ALPHA_CONTENT.length + GAMMA_CONTENT.length;

        assertRefused(archive, limitingTheArchiveOfLength(archive.length, declaredTotal - 1),
                "declared uncompressed total size over the limit");
    }

    @Test
    void declaredEntrySizeAtTheResultOfTheEntryFunctionIsAccepted() throws IOException {
        assertThat(GAMMA_COMPRESSED_LENGTH).isNotEqualTo(ALPHA_CONTENT.length);

        assertThat(scanStructure(zip.build(), limitingAlphaAndGamma(ALPHA_CONTENT.length, GAMMA_CONTENT.length))
                .entries())
                .extracting(ZipStructure.Entry::name)
                .isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void declaredEntrySizeOneByteAboveTheResultOfTheEntryFunctionIsRefused() {
        assertThat(GAMMA_COMPRESSED_LENGTH).isNotEqualTo(ALPHA_CONTENT.length);

        assertRefused(zip.build(), limitingAlphaAndGamma(ALPHA_CONTENT.length, GAMMA_CONTENT.length - 1),
                "declared uncompressed entry size over the limit");
        assertRefused(zip.build(), limitingAlphaAndGamma(ALPHA_CONTENT.length - 1, GAMMA_CONTENT.length),
                "declared uncompressed entry size over the limit");
    }

    @Test
    void archiveOverBothSizeLimitsIsRefusedForTheEntry() {
        ZipLimits limits = new ZipLimits(MAX_ENTRIES, archiveSize -> -1, compressedSize -> -1);

        assertRefused(zip.build(), limits, "declared uncompressed entry size over the limit");
    }

    @Test
    void sizeLimitsRefuseBeforeAnyContentIsRead() {
        ByteSequence sequence = new DelegatingByteSequence(zip.build(), DelegatingByteSequence.Failure.ON_OPEN);
        ZipLimits entryLimit = new ZipLimits(MAX_ENTRIES, archiveSize -> Long.MAX_VALUE, compressedSize -> -1);
        ZipLimits archiveLimit = new ZipLimits(MAX_ENTRIES, archiveSize -> -1, compressedSize -> Long.MAX_VALUE);

        assertThatThrownBy(() -> StrictZipScan.scan(sequence, entryLimit))
                .isExactlyInstanceOf(ZipException.class)
                .hasMessage("declared uncompressed entry size over the limit");
        assertThatThrownBy(() -> StrictZipScan.scan(sequence, archiveLimit))
                .isExactlyInstanceOf(ZipException.class)
                .hasMessage("declared uncompressed total size over the limit");
    }

    @Test
    void compressedSizeBeyondTheCentralDirectoryIsRefusedBeforeTheEntryFunctionIsAsked() {
        gamma.central().compressedSize(0x80000000L);
        ZipLimits limits = new ZipLimits(MAX_ENTRIES, archiveSize -> Long.MAX_VALUE, compressedSize -> {
            if (compressedSize != ALPHA_CONTENT.length) {
                throw new AssertionError("entry function asked about a compressed size of " + compressedSize);
            }
            return Long.MAX_VALUE;
        });

        assertRefused(zip.build(), limits, "entry data runs into the central directory");
    }

    @Test
    void archiveFunctionIsAskedOncePerScanAndEntryFunctionOncePerEntry() throws IOException {
        AtomicInteger archiveFunctionCalls = new AtomicInteger();
        AtomicInteger entryFunctionCalls = new AtomicInteger();
        ZipLimits limits = new ZipLimits(MAX_ENTRIES, archiveSize -> {
            archiveFunctionCalls.incrementAndGet();
            return Long.MAX_VALUE;
        }, compressedSize -> {
            entryFunctionCalls.incrementAndGet();
            return Long.MAX_VALUE;
        });

        scanStructure(zip.build(), limits);

        assertThat(archiveFunctionCalls).hasValue(1);
        assertThat(entryFunctionCalls).hasValue(2);
    }

    @Test
    void runtimeExceptionOfALimitFunctionPassesThroughUnchanged() {
        IllegalStateException failure = new IllegalStateException("limit function failed");
        ZipLimits failingEntryFunction = new ZipLimits(MAX_ENTRIES, archiveSize -> Long.MAX_VALUE, compressedSize -> {
            throw failure;
        });
        ZipLimits failingArchiveFunction = new ZipLimits(MAX_ENTRIES, archiveSize -> {
            throw failure;
        }, compressedSize -> Long.MAX_VALUE);

        assertThatThrownBy(() -> scanStructure(zip.build(), failingEntryFunction)).isSameAs(failure);
        assertThatThrownBy(() -> scanStructure(zip.build(), failingArchiveFunction)).isSameAs(failure);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void entryLimitOfZeroOrBelowRefusesEveryArchiveWithEntries(int maxEntries) {
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("alpha.txt", ALPHA_CONTENT);

        assertRefused(archive.build(), maxEntries, MAX_UNCOMPRESSED_BYTES, "more entries than allowed");
    }

    @Test
    void negativeArchiveLimitRefusesEvenAnArchiveOfEmptyEntries() {
        ZipLimits limits = new ZipLimits(MAX_ENTRIES, archiveSize -> -1, compressedSize -> Long.MAX_VALUE);

        assertRefused(zip.build(), limits, "declared uncompressed total size over the limit");
        assertRefused(archiveOfTwoEmptyEntries(), limits, "declared uncompressed total size over the limit");
    }

    @Test
    void negativeEntryLimitRefusesEvenAnEmptyEntry() {
        ZipLimits limits = new ZipLimits(MAX_ENTRIES, archiveSize -> Long.MAX_VALUE, compressedSize -> -1);

        assertRefused(zip.build(), limits, "declared uncompressed entry size over the limit");
        assertRefused(archiveOfTwoEmptyEntries(), limits, "declared uncompressed entry size over the limit");
    }

    @Test
    void limitOfZeroAcceptsOnlyEmptyEntries() throws IOException {
        ZipLimits limits = new ZipLimits(MAX_ENTRIES, archiveSize -> 0, compressedSize -> 0);

        assertThat(scanStructure(archiveOfTwoEmptyEntries(), limits).entries())
                .extracting(ZipStructure.Entry::name)
                .containsExactly("empty-stored.txt", "empty-deflated.txt");
        assertRefused(zip.build(), limits, "declared uncompressed entry size over the limit");
    }

    @Test
    void byteBeforeTheFirstEntryIsRefused() {
        zip.bytesBeforeFirstEntry(new byte[] {0});

        assertRefused(zip, "data before the first entry");
    }

    @Test
    void unlistedEntryAtTheStartIsRefused() {
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("hidden.txt", ascii("hidden content")).omitFromCentralDirectory();
        archive.stored("alpha.txt", ALPHA_CONTENT);

        assertRefused(archive, "data before the first entry");
    }

    @Test
    void unlistedEntryBetweenTwoListedEntriesIsRefused() {
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("alpha.txt", ALPHA_CONTENT);
        archive.stored("hidden.txt", ascii("hidden content")).omitFromCentralDirectory();
        archive.deflated("gamma.txt", GAMMA_CONTENT);

        assertRefused(archive, "unaccounted bytes between entries");
    }

    @Test
    void zeroPaddingBetweenTwoEntriesIsRefused() {
        gamma.bytesBefore(new byte[4]);

        assertRefused(zip, "unaccounted bytes between entries");
    }

    @Test
    void centralRecordPointingInsideAnotherEntryIsRefused() {
        gamma.central().localHeaderOffset(10);

        assertRefused(zip, "overlapping entries");
    }

    @Test
    void twoCentralRecordsPointingAtTheSameLocalHeaderAreRefused() {
        zip.stored("delta.txt", ALPHA_CONTENT).omitFromPhysicalArea().central().localHeaderOffset(0);

        assertRefused(zip, "overlapping entries");
    }

    @Test
    void unlistedEntryAfterTheLastListedEntryIsRefused() {
        zip.stored("hidden.txt", ascii("hidden content")).omitFromCentralDirectory();

        assertRefused(zip, "data between the last entry and the central directory");
    }

    @Test
    void bytesBetweenTheLastEntryAndTheCentralDirectoryAreRefused() {
        zip.bytesAfterLastEntry(ascii("stray"));

        assertRefused(zip, "data between the last entry and the central directory");
    }

    @Test
    void fewerThanFourBytesBetweenTheLastEntryAndTheCentralDirectoryAreRefused() {
        zip.bytesAfterLastEntry(new byte[] {0x50, 0x4b});

        assertRefused(zip, "data between the last entry and the central directory");
    }

    @Test
    void archiveExtraDataRecordIsRefused() {
        zip.bytesAfterLastEntry(concat(littleEndianInt(0x08064b50), littleEndianInt(0)));

        assertRefused(zip, "archive extra data record");
    }

    @Test
    void centralOffsetPointingAtBytesWithoutTheLocalHeaderSignatureIsRefused() {
        alpha.local().signature(0x12345678);

        assertRefused(zip, "no local header at the offset in the central directory record");
    }

    @Test
    void centralOffsetLeavingNoRoomForALocalHeaderBeforeTheCentralDirectoryIsRefused() {
        zip.stored("delta.txt", ALPHA_CONTENT).omitFromPhysicalArea();
        zip.bytesAfterLastEntry(concat(littleEndianInt(TestZipBuilder.LOCAL_HEADER_SIGNATURE), new byte[10]));

        assertRefused(zip, "no local header at the offset in the central directory record");
    }

    @Test
    void compressedSizeCarryingTheEntryDataPastTheCentralDirectoryStartIsRefused() {
        Entry last = zip.stored("omega.txt", ALPHA_CONTENT);
        last.compressedSize(ALPHA_CONTENT.length + 100).uncompressedSize(ALPHA_CONTENT.length + 100);

        assertRefused(zip, "entry data runs into the central directory");
    }

    @Test
    void localExtraLengthReachingPastTheCentralDirectoryStartIsRefused() {
        gamma.local().extraLength(GAMMA_COMPRESSED_LENGTH + 1);

        assertRefused(zip, "entry data runs into the central directory");
    }

    @Test
    void localNameLengthReachingPastTheCentralDirectoryStartIsRefused() {
        gamma.local().nameLength(GAMMA_NAME_LENGTH + GAMMA_COMPRESSED_LENGTH + 1);

        assertRefused(zip, "entry data runs into the central directory");
    }

    @Test
    void localHeaderWithDifferentFlagsIsRefused() {
        gamma.local().flags(0x0002);

        assertRefused(zip, "flags differ between local header and central directory record");
    }

    @Test
    void localHeaderWithDifferentCompressionMethodIsRefused() {
        gamma.local().method(METHOD_STORED);

        assertRefused(zip, "compression method differs between local header and central directory record");
    }

    @Test
    void localHeaderWithDifferentNameContentIsRefused() {
        gamma.local().name(ascii("gamma.tx_"));

        assertRefused(zip, "entry name differs between local header and central directory record");
    }

    @Test
    void localHeaderWithDifferentNameLengthIsRefused() {
        gamma.local().name(ascii("gamma.txt2"));

        assertRefused(zip, "entry name differs between local header and central directory record");
    }

    @Test
    void localHeaderWithAPrefixOfTheCentralNameIsRefused() {
        gamma.local().name(ascii("gamma.tx"));

        assertRefused(zip, "entry name differs between local header and central directory record");
    }

    @Test
    void localHeaderWithDifferentChecksumIsRefused() {
        gamma.local().crc(crc32(GAMMA_CONTENT) + 1);

        assertRefused(zip, "checksum or sizes differ between local header and central directory record");
    }

    @Test
    void localHeaderWithDifferentCompressedSizeIsRefused() {
        gamma.local().compressedSize(GAMMA_COMPRESSED_LENGTH + 1);

        assertRefused(zip, "checksum or sizes differ between local header and central directory record");
    }

    @Test
    void localHeaderWithDifferentUncompressedSizeIsRefused() {
        gamma.local().uncompressedSize(GAMMA_CONTENT.length + 1);

        assertRefused(zip, "checksum or sizes differ between local header and central directory record");
    }

    @Test
    void descriptorEntryWithPartlyZeroLocalValuesIsRefused() {
        gamma.dataDescriptor(true).local().crc(crc32(GAMMA_CONTENT));

        assertRefused(zip, "checksum or sizes differ between local header and central directory record");
    }

    @Test
    void descriptorEntryWithZeroChecksumButRealSizesInTheLocalHeaderIsRefused() {
        gamma.dataDescriptorWithLocalValues(true).local().crc(0);

        assertRefused(zip, "checksum or sizes differ between local header and central directory record");
    }

    @Test
    void descriptorEntryWithOnlyTheUncompressedSizeInTheLocalHeaderIsRefused() {
        gamma.dataDescriptor(true).local().uncompressedSize(GAMMA_CONTENT.length);

        assertRefused(zip, "checksum or sizes differ between local header and central directory record");
    }

    @Test
    void descriptorEntryWithOnlyTheCompressedSizeInTheLocalHeaderIsRefused() {
        gamma.dataDescriptor(true).local().compressedSize(GAMMA_COMPRESSED_LENGTH);

        assertRefused(zip, "checksum or sizes differ between local header and central directory record");
    }

    @Test
    void zip64ExtraFieldInALocalHeaderWithoutAMarkerValueIsRefused() {
        gamma.local().extra(extraField(EXTRA_FIELD_ZIP64, new byte[8]));

        assertRefused(zip, "ZIP64 extra field without a marker value in its header");
    }

    @Test
    void unicodePathExtraFieldInTheLocalHeaderIsRefused() {
        gamma.local().extra(extraField(EXTRA_FIELD_UNICODE_PATH, ascii("other.txt")));

        assertRefused(zip, "Unicode path extra field");
    }

    @Test
    void malformedExtraFieldInTheLocalHeaderIsRefused() {
        gamma.local().extra(new byte[] {1, 2, 3});

        assertRefused(zip, "malformed extra field");
    }

    @Test
    void zip64MarkerInTheLocalCompressedSizeWithoutAZip64ExtraFieldIsRefused() {
        gamma.local().compressedSize(ZIP64_MARKER_32);

        assertRefused(zip, "ZIP64 marker value without a ZIP64 extra field");
    }

    @Test
    void zip64MarkerInTheLocalUncompressedSizeWithoutAZip64ExtraFieldIsRefused() {
        gamma.local().uncompressedSize(ZIP64_MARKER_32);

        assertRefused(zip, "ZIP64 marker value without a ZIP64 extra field");
    }

    @Test
    void entriesWithBothSizesInAZip64ExtraFieldInBothHeadersAreAccepted() throws IOException {
        alpha.uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(ALPHA_CONTENT.length, ALPHA_CONTENT.length));
        gamma.uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void localHeaderWithOnlyTheUncompressedSizeAtItsMarkerValueIsAccepted() throws IOException {
        gamma.local().uncompressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void localHeaderWithOnlyTheCompressedSizeAtItsMarkerValueIsAccepted() throws IOException {
        gamma.local().compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void zip64ExtraFieldBehindAnUnknownExtraFieldInALocalHeaderIsAccepted() throws IOException {
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(concat(extraField(EXTRA_FIELD_UNKNOWN, ascii("local")),
                        zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH)));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void zip64ExtraFieldInTheLocalHeaderOnlyIsAccepted() throws IOException {
        alpha.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(ALPHA_CONTENT.length, ALPHA_CONTENT.length));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void dataDescriptorEntryWithMarkerSizesAndAnEightByteDescriptorWithSignatureIsRefused() {
        gamma.dataDescriptor(true).descriptor().eightByteSizes();
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32).extra(zip64ExtraField(0, 0));

        assertRefused(zip, "data descriptor with a ZIP64 extra field in the local header");
    }

    @Test
    void dataDescriptorEntryWithZeroSizesAndAnEightByteDescriptorIsRefused() {
        gamma.dataDescriptor(true).descriptor().eightByteSizes();
        gamma.local().extra(zip64ExtraField(0, 0));

        assertRefused(zip, "data descriptor with a ZIP64 extra field in the local header");
    }

    @Test
    void dataDescriptorEntryWithMarkerSizesAndAnEightByteDescriptorWithoutSignatureIsRefused() {
        gamma.dataDescriptor(false).descriptor().eightByteSizes();
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32).extra(zip64ExtraField(0, 0));

        assertRefused(zip, "data descriptor with a ZIP64 extra field in the local header");
    }

    @Test
    void dataDescriptorEntryWithAZip64ExtraFieldAndAFourByteDescriptorIsRefused() {
        gamma.dataDescriptor(true);
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32).extra(zip64ExtraField(0, 0));

        assertRefused(zip, "data descriptor with a ZIP64 extra field in the local header");
    }

    @Test
    void zip64ExtraFieldRepeatingTheRealSizesOfALocalHeaderIsRefused() {
        gamma.local().extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));

        assertRefused(zip, "ZIP64 extra field without a marker value in its header");
    }

    @Test
    void zip64ExtraFieldConflictingWithTheRealSizesOfALocalHeaderIsRefused() {
        gamma.local().extra(zip64ExtraField(GAMMA_CONTENT.length + 1, GAMMA_COMPRESSED_LENGTH + 1));

        assertRefused(zip, "ZIP64 extra field without a marker value in its header");
    }

    @Test
    void localZip64ExtraFieldWithOffsetAndDiskNumberAppendedIsRefused() {
        byte[] sizesOffsetAndDiskNumber = concat(
                zip64Values(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH, GAMMA_LOCAL_HEADER_OFFSET), littleEndianInt(0));
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(extraField(EXTRA_FIELD_ZIP64, sizesOffsetAndDiskNumber));

        assertThat(sizesOffsetAndDiskNumber).hasSize(28);
        assertRefused(zip, "ZIP64 extra field does not hold exactly the prescribed values");
    }

    @Test
    void localZip64ExtraFieldHoldingOneValueBehindOneMarkerIsRefused() {
        gamma.local().uncompressedSize(ZIP64_MARKER_32).extra(zip64ExtraField(GAMMA_CONTENT.length));

        assertRefused(zip, "ZIP64 extra field does not hold exactly the prescribed values");
    }

    @Test
    void localZip64ExtraFieldHoldingOneValueBehindTwoMarkersIsRefused() {
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length));

        assertRefused(zip, "ZIP64 extra field does not hold exactly the prescribed values");
    }

    @Test
    void twoZip64ExtraFieldsInALocalHeaderAreRefused() {
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(concat(zip64ExtraField(GAMMA_CONTENT.length), zip64ExtraField(GAMMA_COMPRESSED_LENGTH)));

        assertRefused(zip, "more than one ZIP64 extra field");
    }

    @ParameterizedTest
    @ValueSource(longs = {0xFFFFFFFFL, 0x1000003E8L, 0xFFFFFFFFFFFFFFFFL})
    void uncompressedSizeOfAllOnesOrMoreInALocalZip64ExtraFieldIsRefused(long size) {
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(size, GAMMA_COMPRESSED_LENGTH));

        assertRefused(zip.build(), MAX_ENTRIES, Long.MAX_VALUE,
                "checksum or sizes differ between local header and central directory record");
    }

    @ParameterizedTest
    @ValueSource(longs = {0xFFFFFFFFL, 0x1000003E8L, 0xFFFFFFFFFFFFFFFFL})
    void compressedSizeOfAllOnesOrMoreInALocalZip64ExtraFieldIsRefused(long compressedSize) {
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, compressedSize));

        assertRefused(zip.build(), MAX_ENTRIES, Long.MAX_VALUE,
                "checksum or sizes differ between local header and central directory record");
    }

    @Test
    void realUncompressedSizeInTheLocalHeaderDifferingFromItsZip64ValueIsRefused() {
        gamma.local().uncompressedSize(GAMMA_CONTENT.length + 1).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));

        assertRefused(zip, "size in the local header differs from its ZIP64 value");
    }

    @Test
    void realCompressedSizeInTheLocalHeaderDifferingFromItsZip64ValueIsRefused() {
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(GAMMA_COMPRESSED_LENGTH + 1)
                .extra(zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH));

        assertRefused(zip, "size in the local header differs from its ZIP64 value");
    }

    @Test
    void localZip64SizesDifferingFromTheCentralRecordAreRefused() {
        gamma.local().uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32)
                .extra(zip64ExtraField(GAMMA_CONTENT.length + 1, GAMMA_COMPRESSED_LENGTH));

        assertRefused(zip, "checksum or sizes differ between local header and central directory record");
    }

    @Test
    void dataDescriptorFlagWithoutRoomForADescriptorIsRefused() {
        gamma.dataDescriptor(false).withoutDescriptorBytes();

        assertRefused(zip, "data descriptor missing");
    }

    @Test
    void dataDescriptorSignatureWithoutRoomForItsFieldsIsRefused() {
        gamma.dataDescriptor(true).withoutDescriptorBytes();
        zip.bytesAfterLastEntry(concat(littleEndianInt(TestZipBuilder.DATA_DESCRIPTOR_SIGNATURE), new byte[8]));

        assertRefused(zip, "data descriptor missing");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dataDescriptorWithDifferentChecksumIsRefused(boolean withSignature) {
        gamma.dataDescriptor(withSignature).descriptor().crc(crc32(GAMMA_CONTENT) + 1);

        assertRefused(zip, "data descriptor differs from central directory record");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dataDescriptorWithDifferentCompressedSizeIsRefused(boolean withSignature) {
        gamma.dataDescriptor(withSignature).descriptor().compressedSize(GAMMA_COMPRESSED_LENGTH + 1);

        assertRefused(zip, "data descriptor differs from central directory record");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dataDescriptorWithDifferentUncompressedSizeIsRefused(boolean withSignature) {
        gamma.dataDescriptor(withSignature).descriptor().uncompressedSize(GAMMA_CONTENT.length + 1);

        assertRefused(zip, "data descriptor differs from central directory record");
    }

    @Test
    void dataDescriptorWithoutSignatureWhoseChecksumEqualsTheSignatureIsRefused() {
        TestZipBuilder descriptorBeforeAnotherEntry = new TestZipBuilder();
        descriptorBeforeAnotherEntry.deflated("gamma.txt", GAMMA_CONTENT)
                .crc(TestZipBuilder.DATA_DESCRIPTOR_SIGNATURE)
                .dataDescriptor(false);
        descriptorBeforeAnotherEntry.stored("alpha.txt", ALPHA_CONTENT);
        gamma.crc(TestZipBuilder.DATA_DESCRIPTOR_SIGNATURE).dataDescriptor(false);

        assertRefused(descriptorBeforeAnotherEntry, "data descriptor differs from central directory record");
        assertRefused(zip, "data descriptor missing");
    }

    @Test
    void storedEntryContentNotMatchingTheDeclaredChecksumIsRefused() {
        alpha.dataWithoutHeaderUpdate(ascii("ALPHA CONTENT"));

        assertRefused(zip, "entry content does not match the declared size or checksum");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, -1})
    void storedEntryDeclaringAnotherLengthThanItsContentIsRefused(int difference) {
        alpha.compressedSize(ALPHA_CONTENT.length + difference).uncompressedSize(ALPHA_CONTENT.length + difference);

        assertRefused(zip, "entry content does not match the declared size or checksum");
    }

    @Test
    void deflatedEntryWithWrongDeclaredChecksumIsRefused() {
        gamma.crc(crc32(GAMMA_CONTENT) + 1);

        assertRefused(zip, "entry content does not match the declared size or checksum");
    }

    @Test
    void deflatedEntryInflatingToFewerBytesThanDeclaredIsRefused() {
        gamma.uncompressedSize(GAMMA_CONTENT.length + 1);

        assertRefused(zip, "entry content does not match the declared size or checksum");
    }

    @Test
    void deflatedEntryInflatingToMoreBytesThanDeclaredIsRefused() {
        gamma.uncompressedSize(GAMMA_CONTENT.length - 1);

        assertRefused(zip, "entry inflates to more than its declared size");
    }

    @Test
    void bytesAfterTheEndOfTheDeflateStreamInsideTheEntryDataAreRefused() {
        gamma.data(concat(deflate(GAMMA_CONTENT), ascii("hidden")));

        assertRefused(zip, "deflate stream ends before the end of the entry data");
    }

    @Test
    void deflateStreamCutShortIsRefused() {
        byte[] deflated = deflate(GAMMA_CONTENT);
        gamma.data(Arrays.copyOf(deflated, deflated.length - 2));

        assertRefused(zip, "deflate stream does not end inside the entry data");
    }

    @Test
    void deflatedEntryWithZeroCompressedBytesIsRefused() {
        gamma.data(new byte[0]);

        assertRefused(zip, "deflate stream does not end inside the entry data");
    }

    @Test
    void entryDataThatIsNotADeflateStreamIsRefused() {
        byte[] reservedBlockType = new byte[8];
        Arrays.fill(reservedBlockType, (byte) 0xFF);
        gamma.data(reservedBlockType);

        assertRefused(zip, "entry data is not a deflate stream");
    }

    @Test
    void entriesLongerThanOneReadBufferAreAccepted() throws IOException {
        byte[] content = incompressibleContent(3 * READ_BUFFER_LENGTH);
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("stored.bin", content);
        archive.deflated("deflated.bin", content);

        assertThat(deflate(content)).hasSizeGreaterThan(2 * READ_BUFFER_LENGTH);
        assertThat(scan(archive.build())).containsExactly("stored.bin", "deflated.bin");
    }

    @Test
    void bytesAfterTheEndOfADeflateStreamLongerThanOneReadBufferAreRefused() {
        byte[] content = incompressibleContent(3 * READ_BUFFER_LENGTH);
        gamma.data(concat(deflate(content), ascii("hidden"))).uncompressedSize(content.length).crc(crc32(content));

        assertRefused(zip, "deflate stream ends before the end of the entry data");
    }

    @Test
    void deflateStreamCutShortAfterTheFirstReadBufferIsRefused() {
        byte[] content = incompressibleContent(3 * READ_BUFFER_LENGTH);
        byte[] deflated = deflate(content);
        gamma.data(Arrays.copyOf(deflated, deflated.length - 2)).uncompressedSize(content.length).crc(crc32(content));

        assertRefused(zip, "deflate stream does not end inside the entry data");
    }

    @Test
    void entryContentResemblingZipRecordsIsAccepted() throws IOException {
        byte[] contentThatIsAnArchive = zip.build();
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("stored-archive.bin", contentThatIsAnArchive);
        archive.deflated("deflated-archive.bin", contentThatIsAnArchive);

        assertThat(scan(archive.build())).containsExactly("stored-archive.bin", "deflated-archive.bin");
    }

    @Test
    void centralDirectoryInADifferentOrderYieldsTheStoredOrder() throws IOException {
        Entry delta = zip.deflated("delta.txt", ascii("delta content"));
        zip.centralOrder(delta, alpha, gamma);

        assertThat(scan(zip.build())).containsExactly("alpha.txt", "gamma.txt", "delta.txt");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dataDescriptorWithZeroPlaceholdersInTheLocalHeaderIsAccepted(boolean withSignature) throws IOException {
        gamma.dataDescriptor(withSignature);
        zip.deflated("delta.txt", ascii("delta content")).dataDescriptor(withSignature);

        assertThat(scan(zip.build())).containsExactly("alpha.txt", "gamma.txt", "delta.txt");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dataDescriptorWithRealValuesInTheLocalHeaderIsAccepted(boolean withSignature) throws IOException {
        gamma.dataDescriptorWithLocalValues(withSignature);

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void unknownExtraFieldInTheLocalHeaderIsAccepted() throws IOException {
        gamma.local().extra(extraField(EXTRA_FIELD_UNKNOWN, ascii("local")));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void unknownExtraFieldInTheCentralRecordIsAccepted() throws IOException {
        gamma.central().extra(extraField(EXTRA_FIELD_UNKNOWN, ascii("central")));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void unknownExtraFieldsWithDifferentBytesInBothHeadersAreAccepted() throws IOException {
        gamma.local().extra(extraField(EXTRA_FIELD_UNKNOWN, ascii("local")));
        gamma.central().extra(concat(extraField(EXTRA_FIELD_UNKNOWN, ascii("central")), extraField(0xBEEF, new byte[0])));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void extraFieldThatIsOnlyPaddingIsAccepted() throws IOException {
        gamma.extra(extraField(EXTRA_FIELD_UNKNOWN, new byte[12]));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void timestampsDifferingBetweenLocalHeaderAndCentralRecordAreAccepted() throws IOException {
        gamma.local().time(1 << 11).date((2020 - 1980) << 9 | 6 << 5 | 15);

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void centralRecordFileCommentIsAccepted() throws IOException {
        alpha.central().comment(ascii("a file comment"));

        assertThat(scan(zip.build())).isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void zeroLengthContentIsAcceptedStoredAndDeflated() throws IOException {
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("empty-stored.txt", new byte[0]);
        archive.deflated("empty-deflated.txt", new byte[0]);

        assertThat(scan(archive.build())).containsExactly("empty-stored.txt", "empty-deflated.txt");
    }

    @Test
    void archiveBehindAnotherByteSequenceImplementationIsScanned() throws IOException {
        ByteSequence sequence = new DelegatingByteSequence(zip.build(), DelegatingByteSequence.Failure.NONE);

        assertThat(StrictZipScan.scan(sequence, DEFAULT_LIMITS).entries())
                .extracting(ZipStructure.Entry::name)
                .isEqualTo(ALPHA_AND_GAMMA);
    }

    @Test
    void failureOfTheByteSourceIsNotReportedAsARefusal() {
        ByteSequence sequence = new DelegatingByteSequence(zip.build(), DelegatingByteSequence.Failure.ON_OPEN);

        assertThatThrownBy(() -> StrictZipScan.scan(sequence, DEFAULT_LIMITS))
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("byte source failed")
                .hasNoCause();
    }

    @Test
    void failureOfAnOpenedStreamOfTheByteSourceIsNotReportedAsARefusal() {
        ByteSequence sequence = new DelegatingByteSequence(zip.build(), DelegatingByteSequence.Failure.ON_READ);

        assertThatThrownBy(() -> StrictZipScan.scan(sequence, DEFAULT_LIMITS))
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("stream of the byte source failed")
                .hasNoCause();
    }

    @Test
    void failureOfTheByteSourceOnADeflatedEntryIsNotReportedAsARefusal() {
        ByteSequence sequence = new DelegatingByteSequence(archiveOfOneDeflatedEntry(),
                DelegatingByteSequence.Failure.ON_OPEN);

        assertThatThrownBy(() -> StrictZipScan.scan(sequence, DEFAULT_LIMITS))
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("byte source failed")
                .hasNoCause();
    }

    @Test
    void failureOfAnOpenedStreamOnADeflatedEntryIsNotReportedAsARefusal() {
        ByteSequence sequence = new DelegatingByteSequence(archiveOfOneDeflatedEntry(),
                DelegatingByteSequence.Failure.ON_READ);

        assertThatThrownBy(() -> StrictZipScan.scan(sequence, DEFAULT_LIMITS))
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("stream of the byte source failed")
                .hasNoCause();
    }

    @Test
    void storedAndDeflatedEntriesAreLocatedInTheArchive() throws IOException {
        assertThat(scanStructure(zip.build())).isEqualTo(new ZipStructure(
                List.of(alphaEntry(GAMMA_DATA_END), gammaEntry(GAMMA_DATA_END + ALPHA_CENTRAL_RECORD_LENGTH, 0)),
                END_RECORD_OFFSET, false));
    }

    @Test
    void endOfCentralDirectoryOffsetPointsToTheEndRecordInFrontOfTheArchiveComment() throws IOException {
        byte[] comment = ascii("an archive comment");
        byte[] archive = zip.comment(comment).build();

        assertThat(END_RECORD_OFFSET).isEqualTo(archive.length - comment.length - END_RECORD_LENGTH);
        assertThat(scanStructure(archive)).isEqualTo(new ZipStructure(
                List.of(alphaEntry(GAMMA_DATA_END), gammaEntry(GAMMA_DATA_END + ALPHA_CENTRAL_RECORD_LENGTH, 0)),
                END_RECORD_OFFSET, false));
    }

    @Test
    void endOfCentralDirectoryOffsetPointsToTheEndRecordBehindTheZip64EndRecords() throws IOException {
        zip.zip64EndRecord();
        byte[] archive = zip.build();
        int endRecordOffset = END_RECORD_OFFSET + ZIP64_END_RECORD_LENGTH + ZIP64_LOCATOR_LENGTH;

        assertThat(endRecordOffset).isEqualTo(archive.length - END_RECORD_LENGTH);
        assertThat(scanStructure(archive)).isEqualTo(new ZipStructure(
                List.of(alphaEntry(GAMMA_DATA_END), gammaEntry(GAMMA_DATA_END + ALPHA_CENTRAL_RECORD_LENGTH, 0)),
                endRecordOffset, true));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void localEntryEndCoversTheDataDescriptorAndFileDataEndDoesNot(boolean withSignature) throws IOException {
        gamma.dataDescriptor(withSignature);
        int descriptorLength = DATA_DESCRIPTOR_FIELDS_LENGTH + (withSignature ? 4 : 0);
        int directoryOffset = GAMMA_DATA_END + descriptorLength;

        assertThat(scanStructure(zip.build())).isEqualTo(new ZipStructure(
                List.of(alphaEntry(directoryOffset),
                        gammaEntry(directoryOffset + ALPHA_CENTRAL_RECORD_LENGTH, descriptorLength)),
                END_RECORD_OFFSET + descriptorLength, false));
    }

    @Test
    void fileDataOffsetLiesBehindTheExtraFieldOfTheLocalHeader() throws IOException {
        byte[] extra = extraField(EXTRA_FIELD_UNKNOWN, new byte[] {1, 2, 3});
        gamma.local().extra(extra);

        ZipStructure.Entry scannedGamma = scanStructure(zip.build()).entries().get(1);

        assertThat(scannedGamma.fileDataOffset())
                .isEqualTo(GAMMA_LOCAL_HEADER_OFFSET + LOCAL_HEADER_LENGTH + GAMMA_NAME_LENGTH + extra.length);
    }

    @Test
    void sizesInAZip64ExtraFieldAreReportedResolvedWithTheFileDataBehindThatExtraField() throws IOException {
        byte[] zip64 = zip64ExtraField(GAMMA_CONTENT.length, GAMMA_COMPRESSED_LENGTH);
        assertThat(zip64).hasSize(20);
        assertThat(GAMMA_COMPRESSED_LENGTH).isNotEqualTo(GAMMA_CONTENT.length);
        gamma.uncompressedSize(ZIP64_MARKER_32).compressedSize(ZIP64_MARKER_32).extra(zip64);

        ZipStructure.Entry scannedGamma = scanStructure(zip.build()).entries().get(1);

        assertThat(scannedGamma.uncompressedSize()).isEqualTo(GAMMA_CONTENT.length);
        assertThat(scannedGamma.fileDataOffset()).isEqualTo(GAMMA_DATA_OFFSET + zip64.length);
        assertThat(scannedGamma.fileDataEnd()).isEqualTo(GAMMA_DATA_END + zip64.length);
    }

    @Test
    void centralHeaderEndCoversItsExtraFieldAndFileComment() throws IOException {
        byte[] extra = extraField(EXTRA_FIELD_UNKNOWN, new byte[] {1, 2, 3});
        byte[] comment = ascii("a file comment");
        alpha.central().extra(extra).comment(comment);

        List<ZipStructure.Entry> entries = scanStructure(zip.build()).entries();

        assertThat(entries.get(0).centralHeaderEnd()).isEqualTo(entries.get(0).centralHeaderOffset()
                + CENTRAL_RECORD_LENGTH + ALPHA_NAME_LENGTH + extra.length + comment.length);
        assertThat(entries.get(1).centralHeaderOffset()).isEqualTo(entries.get(0).centralHeaderEnd());
    }

    @Test
    void entriesFollowTheStoredOrderWhileCentralHeaderOffsetsFollowTheCentralDirectory() throws IOException {
        zip.centralOrder(gamma, alpha);

        assertThat(scanStructure(zip.build())).isEqualTo(new ZipStructure(
                List.of(alphaEntry(GAMMA_DATA_END + GAMMA_CENTRAL_RECORD_LENGTH), gammaEntry(GAMMA_DATA_END, 0)),
                END_RECORD_OFFSET, false));
    }

    @Test
    void scannedEntriesCannotBeModified() throws IOException {
        List<ZipStructure.Entry> entries = scanStructure(zip.build()).entries();

        assertThatThrownBy(entries::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    private static List<String> scan(byte[] archive) throws IOException {
        return scan(archive, MAX_ENTRIES, MAX_UNCOMPRESSED_BYTES);
    }

    private static List<String> scan(byte[] archive, int maxEntries, long maxUncompressedBytes) throws IOException {
        return scanStructure(archive, maxEntries, maxUncompressedBytes).entries().stream()
                .map(ZipStructure.Entry::name)
                .toList();
    }

    private static ZipStructure scanStructure(byte[] archive) throws IOException {
        return scanStructure(archive, MAX_ENTRIES, MAX_UNCOMPRESSED_BYTES);
    }

    private static ZipStructure scanStructure(byte[] archive, int maxEntries, long maxUncompressedBytes)
            throws IOException {
        return scanStructure(archive, withoutEntrySizeLimit(maxEntries, maxUncompressedBytes));
    }

    private static ZipStructure scanStructure(byte[] archive, ZipLimits limits) throws IOException {
        return StrictZipScan.scan(new ArrayByteSequence(archive), limits);
    }

    private static ZipLimits withoutEntrySizeLimit(int maxEntries, long maxUncompressedBytes) {
        return new ZipLimits(maxEntries, archiveSize -> maxUncompressedBytes, compressedSize -> Long.MAX_VALUE);
    }

    private static ZipLimits limitingTheArchiveOfLength(int expectedArchiveLength, long limit) {
        return new ZipLimits(MAX_ENTRIES, archiveSize -> archiveSize == expectedArchiveLength ? limit : -1,
                compressedSize -> Long.MAX_VALUE);
    }

    private static ZipLimits limitingAlphaAndGamma(long alphaLimit, long gammaLimit) {
        return new ZipLimits(MAX_ENTRIES, archiveSize -> Long.MAX_VALUE, compressedSize -> {
            if (compressedSize == ALPHA_CONTENT.length) {
                return alphaLimit;
            }
            if (compressedSize == GAMMA_COMPRESSED_LENGTH) {
                return gammaLimit;
            }
            return -1;
        });
    }

    private static ZipStructure.Entry alphaEntry(int centralHeaderOffset) {
        return new ZipStructure.Entry("alpha.txt", centralHeaderOffset,
                centralHeaderOffset + ALPHA_CENTRAL_RECORD_LENGTH, 0, GAMMA_LOCAL_HEADER_OFFSET, ALPHA_DATA_OFFSET,
                GAMMA_LOCAL_HEADER_OFFSET, ALPHA_CONTENT.length, false);
    }

    private static ZipStructure.Entry gammaEntry(int centralHeaderOffset, int descriptorLength) {
        return new ZipStructure.Entry("gamma.txt", centralHeaderOffset,
                centralHeaderOffset + GAMMA_CENTRAL_RECORD_LENGTH, GAMMA_LOCAL_HEADER_OFFSET,
                GAMMA_DATA_END + descriptorLength, GAMMA_DATA_OFFSET, GAMMA_DATA_END, GAMMA_CONTENT.length, true);
    }

    private static byte[] archiveOfOneDeflatedEntry() {
        TestZipBuilder archive = new TestZipBuilder();
        archive.deflated("gamma.txt", GAMMA_CONTENT);
        return archive.build();
    }

    private static byte[] archiveOfTwoEmptyEntries() {
        TestZipBuilder archive = new TestZipBuilder();
        archive.stored("empty-stored.txt", new byte[0]);
        archive.deflated("empty-deflated.txt", new byte[0]);
        return archive.build();
    }

    private static void assertRefused(TestZipBuilder archive, String description) {
        assertRefused(archive.build(), description);
    }

    private static void assertRefused(byte[] archive, String description) {
        assertRefused(archive, MAX_ENTRIES, MAX_UNCOMPRESSED_BYTES, description);
    }

    private static void assertRefused(byte[] archive, int maxEntries, long maxUncompressedBytes, String description) {
        assertRefused(archive, withoutEntrySizeLimit(maxEntries, maxUncompressedBytes), description);
    }

    private static void assertRefused(byte[] archive, ZipLimits limits, String description) {
        assertThatThrownBy(() -> scanStructure(archive, limits))
                .isExactlyInstanceOf(ZipException.class)
                .hasMessage(description);
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] endRecordDeclaringCommentLength(int commentLength) {
        byte[] endRecord = new byte[END_RECORD_LENGTH];
        System.arraycopy(littleEndianInt(TestZipBuilder.END_RECORD_SIGNATURE), 0, endRecord, 0, 4);
        endRecord[20] = (byte) commentLength;
        endRecord[21] = (byte) (commentLength >>> 8);
        return endRecord;
    }

    private static byte[] incompressibleContent(int length) {
        byte[] content = new byte[length];
        new Random(1).nextBytes(content);
        return content;
    }

    private static byte[] zip64Values(long... values) {
        byte[] field = zip64ExtraField(values);
        return Arrays.copyOfRange(field, 4, field.length);
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] concat(byte[] first, byte[] second) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(first);
        out.writeBytes(second);
        return out.toByteArray();
    }
}
