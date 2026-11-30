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

import ee.openeid.siva.validation.util.ByteSequence;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipException;

/** Accepts only archives whose layout leaves a ZIP reader no choice; the first broken rule refuses the archive. */
public final class StrictZipScan {

    private static final int END_RECORD_SIGNATURE = 0x06054b50;
    private static final int ZIP64_LOCATOR_SIGNATURE = 0x07064b50;
    private static final int ZIP64_END_RECORD_SIGNATURE = 0x06064b50;
    private static final int CENTRAL_RECORD_SIGNATURE = 0x02014b50;
    private static final int DIGITAL_SIGNATURE_SIGNATURE = 0x05054b50;
    private static final int LOCAL_HEADER_SIGNATURE = 0x04034b50;
    private static final int DATA_DESCRIPTOR_SIGNATURE = 0x08074b50;
    private static final int ARCHIVE_EXTRA_DATA_SIGNATURE = 0x08064b50;

    private static final int SIGNATURE_LENGTH = 4;
    private static final int END_RECORD_LENGTH = 22;
    private static final int MAX_ARCHIVE_COMMENT_LENGTH = 0xFFFF;
    private static final int ZIP64_LOCATOR_LENGTH = 20;
    private static final int ZIP64_END_RECORD_LENGTH = 56;
    private static final int ZIP64_END_RECORD_DECLARED_SIZE = ZIP64_END_RECORD_LENGTH - 12;
    private static final int CENTRAL_RECORD_LENGTH = 46;
    private static final int LOCAL_HEADER_LENGTH = 30;
    private static final int DATA_DESCRIPTOR_FIELDS_LENGTH = 12;
    private static final int EXTRA_FIELD_HEADER_LENGTH = 4;
    private static final int ZIP64_VALUE_LENGTH = 8;
    private static final int LOCAL_ZIP64_EXTRA_FIELD_LENGTH = 2 * ZIP64_VALUE_LENGTH;

    private static final int FLAG_DATA_DESCRIPTOR = 0x0008;
    private static final int FLAG_UTF8_NAME = 0x0800;
    private static final int ACCEPTED_FLAGS = 0x0002 | 0x0004 | FLAG_DATA_DESCRIPTOR | FLAG_UTF8_NAME;
    private static final int METHOD_STORED = 0;
    private static final int METHOD_DEFLATED = 8;
    private static final int EXTRA_FIELD_ZIP64 = 0x0001;
    private static final int EXTRA_FIELD_UNICODE_PATH = 0x7075;
    private static final int ZIP64_MARKER_16 = 0xFFFF;
    private static final long ZIP64_MARKER_32 = 0xFFFFFFFFL;

    private static final long NOT_FOUND = -1;
    private static final int BUFFER_SIZE = 8192;

    private static final String MULTI_VOLUME_ARCHIVE = "multi-volume archive";
    private static final String ENTRY_COUNTS_DIFFER = "entry counts in the end record differ";
    private static final String FEWER_CENTRAL_RECORDS = "fewer central directory records than declared";
    private static final String MALFORMED_EXTRA_FIELD = "malformed extra field";
    private static final String ZIP64_EXTRA_FIELD_WITHOUT_MARKER =
            "ZIP64 extra field without a marker value in its header";
    private static final String ZIP64_MARKER_WITHOUT_EXTRA_FIELD = "ZIP64 marker value without a ZIP64 extra field";
    private static final String ZIP64_EXTRA_FIELD_NOT_AS_PRESCRIBED =
            "ZIP64 extra field does not hold exactly the prescribed values";
    private static final String NO_LOCAL_HEADER = "no local header at the offset in the central directory record";
    private static final String ENTRY_DATA_RUNS_INTO_DIRECTORY = "entry data runs into the central directory";
    private static final String LOCAL_VALUES_DIFFER =
            "checksum or sizes differ between local header and central directory record";
    private static final String DATA_DESCRIPTOR_MISSING = "data descriptor missing";
    private static final String NOT_A_DEFLATE_STREAM = "entry data is not a deflate stream";
    private static final String DEFLATE_STREAM_UNFINISHED = "deflate stream does not end inside the entry data";
    private static final String CONTENT_MISMATCH = "entry content does not match the declared size or checksum";

    private final ByteSequence zip;
    private final ZipLimits limits;

    private StrictZipScan(ByteSequence zip, ZipLimits limits) {
        this.zip = Objects.requireNonNull(zip);
        this.limits = Objects.requireNonNull(limits);
    }

    public static ZipStructure scan(ByteSequence zip, ZipLimits limits) throws IOException {
        return new StrictZipScan(zip, limits).scan();
    }

    private ZipStructure scan() throws IOException {
        EndRecord endRecord = locateEndRecord();
        List<CentralRecord> centralRecords = readCentralRecords(endRecord);
        requireUniqueNames(centralRecords);
        requireDeclaredSizesWithinLimits(centralRecords, endRecord.directoryOffset());
        centralRecords.sort(Comparator.comparingLong(CentralRecord::localHeaderOffset));
        List<ZipStructure.Entry> entries = walkEntries(centralRecords, endRecord.directoryOffset());
        return new ZipStructure(entries, index(endRecord.offset()), endRecord.zip64());
    }

    private EndRecord locateEndRecord() throws ZipException {
        long offset = lastEndRecordSignatureOffset();
        require(offset != NOT_FOUND, "no end of central directory record");
        require(endRecordReachesEndOfArchive(offset),
                "end of central directory record and its comment do not reach exactly to the end of the archive");
        require(u16(offset + 4) == 0 && u16(offset + 6) == 0, MULTI_VOLUME_ARCHIVE);
        EndRecord endRecord = holdsZip64Marker(offset) ? readZip64EndRecord(offset) : readClassicEndRecord(offset);
        require(endRecord.entryCount() != 0, "no entries");
        require(endRecord.entryCount() <= limits.maxEntries(), "more entries than allowed");
        require(endRecord.directoryReachesItsEnd(), endRecord.zip64()
                ? "central directory does not end where the ZIP64 end record starts"
                : "central directory does not end where the end record starts");
        return endRecord;
    }

    private long lastEndRecordSignatureOffset() {
        long searchStart = Math.max(0, (long) zip.length() - END_RECORD_LENGTH - MAX_ARCHIVE_COMMENT_LENGTH);
        for (long offset = (long) zip.length() - END_RECORD_LENGTH; offset >= searchStart; offset--) {
            if (i32(offset) == END_RECORD_SIGNATURE) {
                return offset;
            }
        }
        return NOT_FOUND;
    }

    private boolean endRecordReachesEndOfArchive(long offset) {
        return offset + END_RECORD_LENGTH + u16(offset + 20) == zip.length();
    }

    private boolean isPrecededByZip64Locator(long endRecordOffset) {
        long locatorOffset = endRecordOffset - ZIP64_LOCATOR_LENGTH;
        return locatorOffset >= 0 && i32(locatorOffset) == ZIP64_LOCATOR_SIGNATURE;
    }

    private boolean holdsZip64Marker(long endRecordOffset) {
        return u16(endRecordOffset + 8) == ZIP64_MARKER_16 || u16(endRecordOffset + 10) == ZIP64_MARKER_16
                || u32(endRecordOffset + 12) == ZIP64_MARKER_32 || u32(endRecordOffset + 16) == ZIP64_MARKER_32;
    }

    private EndRecord readClassicEndRecord(long offset) throws ZipException {
        require(!isPrecededByZip64Locator(offset), "ZIP64 end records behind an end record without a marker value");
        require(u16(offset + 8) == u16(offset + 10), ENTRY_COUNTS_DIFFER);
        return new EndRecord(offset, offset, u16(offset + 10), u32(offset + 16), u32(offset + 12), false);
    }

    private EndRecord readZip64EndRecord(long endRecordOffset) throws ZipException {
        require(isPrecededByZip64Locator(endRecordOffset),
                "ZIP64 marker value in the end record without ZIP64 end records");
        long locator = endRecordOffset - ZIP64_LOCATOR_LENGTH;
        long record = zip64EndRecordOffset(locator);
        require(u64(record + 4) == ZIP64_END_RECORD_DECLARED_SIZE, "ZIP64 end record does not have its fixed length");
        require(record + ZIP64_END_RECORD_LENGTH == locator, "ZIP64 end record does not end where its locator starts");
        require(u32(record + 16) == 0 && u32(record + 20) == 0, MULTI_VOLUME_ARCHIVE);
        long entriesOnDisk = u64(record + 24);
        long entryCount = u64(record + 32);
        long directorySize = u64(record + 40);
        long directoryOffset = u64(record + 48);
        require(entriesOnDisk >= 0 && entryCount >= 0 && directorySize >= 0 && directoryOffset >= 0,
                "ZIP64 end record value with the top bit set");
        require(entriesOnDisk == entryCount, ENTRY_COUNTS_DIFFER);
        require(isMarkerOrValue(u16(endRecordOffset + 8), ZIP64_MARKER_16, entriesOnDisk)
                && isMarkerOrValue(u16(endRecordOffset + 10), ZIP64_MARKER_16, entryCount)
                && isMarkerOrValue(u32(endRecordOffset + 12), ZIP64_MARKER_32, directorySize)
                && isMarkerOrValue(u32(endRecordOffset + 16), ZIP64_MARKER_32, directoryOffset),
                "end record field differs from its ZIP64 value");
        return new EndRecord(endRecordOffset, record, entryCount, directoryOffset, directorySize, true);
    }

    private long zip64EndRecordOffset(long locator) throws ZipException {
        require(u32(locator + 4) == 0 && u32(locator + 16) <= 1, MULTI_VOLUME_ARCHIVE);
        long record = u64(locator + 8);
        require(record >= 0 && record <= locator - ZIP64_END_RECORD_LENGTH
                && i32(record) == ZIP64_END_RECORD_SIGNATURE, "ZIP64 locator does not point to a ZIP64 end record");
        return record;
    }

    private static boolean isMarkerOrValue(long field, long marker, long zip64Value) {
        return field == marker || field == zip64Value;
    }

    private List<CentralRecord> readCentralRecords(EndRecord endRecord) throws ZipException {
        long directoryEnd = endRecord.directoryEnd();
        require(endRecord.entryCount() * CENTRAL_RECORD_LENGTH <= endRecord.directorySize(), FEWER_CENTRAL_RECORDS);
        int entryCount = Math.toIntExact(endRecord.entryCount());
        List<CentralRecord> centralRecords = new ArrayList<>(entryCount);
        long position = endRecord.directoryOffset();
        for (int i = 0; i < entryCount; i++) {
            CentralRecord centralRecord = readCentralRecord(position, directoryEnd);
            centralRecords.add(centralRecord);
            position = centralRecord.end();
        }
        requireNoBytesAfterLastCentralRecord(position, directoryEnd);
        return centralRecords;
    }

    private CentralRecord readCentralRecord(long position, long directoryEnd) throws ZipException {
        require(position + CENTRAL_RECORD_LENGTH <= directoryEnd && i32(position) == CENTRAL_RECORD_SIGNATURE,
                FEWER_CENTRAL_RECORDS);
        int flags = u16(position + 8);
        int method = u16(position + 10);
        long crc = u32(position + 16);
        int nameLength = u16(position + 28);
        int extraLength = u16(position + 30);
        int commentLength = u16(position + 32);
        int diskNumber = u16(position + 34);
        long nameOffset = position + CENTRAL_RECORD_LENGTH;
        long extraOffset = nameOffset + nameLength;
        long end = extraOffset + extraLength + commentLength;
        require(end <= directoryEnd, "central directory record runs past the central directory");
        require(diskNumber == 0, MULTI_VOLUME_ARCHIVE);
        Zip64ExtraField zip64 = findZip64ExtraField(extraOffset, extraLength);
        CentralValues values = resolveCentralValues(position, zip64);
        long size = values.size();
        long compressedSize = values.compressedSize();
        long localHeaderOffset = values.localHeaderOffset();
        require(isBelowZip64Marker(size) && isBelowZip64Marker(compressedSize), "entry size of 0xFFFFFFFF or more");
        require(localHeaderOffset >= 0, NO_LOCAL_HEADER);
        requireAcceptedFeatures(flags, method, compressedSize, size);
        String name = decodeName(nameOffset, nameLength, flags);
        require(!name.endsWith("/") || size == 0, "directory entry with content");
        return new CentralRecord(position, end, name, nameOffset, nameLength, flags, method, crc, compressedSize, size,
                localHeaderOffset);
    }

    private static void requireAcceptedFeatures(int flags, int method, long compressedSize, long size)
            throws ZipException {
        require((flags & ~ACCEPTED_FLAGS) == 0, "unsupported general purpose flag");
        require(method == METHOD_STORED || method == METHOD_DEFLATED, "unsupported compression method");
        if (method == METHOD_STORED) {
            require((flags & FLAG_DATA_DESCRIPTOR) == 0, "stored entry with a data descriptor");
            require(compressedSize == size, "stored entry with differing compressed and uncompressed sizes");
        }
    }

    private Zip64ExtraField findZip64ExtraField(long offset, int length) throws ZipException {
        Zip64ExtraField zip64 = null;
        long end = offset + length;
        long position = offset;
        while (position < end) {
            require(position + EXTRA_FIELD_HEADER_LENGTH <= end, MALFORMED_EXTRA_FIELD);
            int headerId = u16(position);
            int dataLength = u16(position + 2);
            require(headerId != EXTRA_FIELD_UNICODE_PATH, "Unicode path extra field");
            if (headerId == EXTRA_FIELD_ZIP64) {
                require(zip64 == null, "more than one ZIP64 extra field");
                zip64 = new Zip64ExtraField(position + EXTRA_FIELD_HEADER_LENGTH, dataLength);
            }
            position += EXTRA_FIELD_HEADER_LENGTH + dataLength;
        }
        require(position == end, MALFORMED_EXTRA_FIELD);
        return zip64;
    }

    private CentralValues resolveCentralValues(long record, Zip64ExtraField zip64) throws ZipException {
        long size = u32(record + 24);
        long compressedSize = u32(record + 20);
        long localHeaderOffset = u32(record + 42);
        int markers = markerCount(size, compressedSize, localHeaderOffset);
        requireZip64ExtraFieldExactlyBehindMarker(zip64, markers > 0);
        if (zip64 == null) {
            return new CentralValues(size, compressedSize, localHeaderOffset);
        }
        require(zip64.dataLength() == markers * ZIP64_VALUE_LENGTH, ZIP64_EXTRA_FIELD_NOT_AS_PRESCRIBED);
        long position = zip64.dataOffset();
        if (size == ZIP64_MARKER_32) {
            size = u64(position);
            position += ZIP64_VALUE_LENGTH;
        }
        if (compressedSize == ZIP64_MARKER_32) {
            compressedSize = u64(position);
            position += ZIP64_VALUE_LENGTH;
        }
        if (localHeaderOffset == ZIP64_MARKER_32) {
            localHeaderOffset = u64(position);
        }
        return new CentralValues(size, compressedSize, localHeaderOffset);
    }

    private static int markerCount(long... values) {
        int markers = 0;
        for (long value : values) {
            if (value == ZIP64_MARKER_32) {
                markers++;
            }
        }
        return markers;
    }

    private static void requireZip64ExtraFieldExactlyBehindMarker(Zip64ExtraField zip64, boolean headerHoldsMarker)
            throws ZipException {
        require(zip64 == null || headerHoldsMarker, ZIP64_EXTRA_FIELD_WITHOUT_MARKER);
        require(zip64 != null || !headerHoldsMarker, ZIP64_MARKER_WITHOUT_EXTRA_FIELD);
    }

    private static boolean isBelowZip64Marker(long size) {
        return size >= 0 && size < ZIP64_MARKER_32;
    }

    private String decodeName(long offset, int length, int flags) throws ZipException {
        require(length > 0, "empty entry name");
        byte[] name = new byte[length];
        zip.getBytes(index(offset), name, 0, length);
        require(!containsNul(name), "NUL byte in entry name");
        String decoded = decodeStrictUtf8(name);
        require(isAscii(name) || (flags & FLAG_UTF8_NAME) != 0, "non-ASCII entry name without the UTF-8 flag");
        return decoded;
    }

    private static boolean containsNul(byte[] name) {
        for (byte nameByte : name) {
            if (nameByte == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAscii(byte[] name) {
        for (byte nameByte : name) {
            if (nameByte < 0) {
                return false;
            }
        }
        return true;
    }

    private static String decodeStrictUtf8(byte[] name) throws ZipException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(name))
                    .toString();
        } catch (CharacterCodingException e) {
            throw refusal("entry name is not valid UTF-8");
        }
    }

    private void requireNoBytesAfterLastCentralRecord(long position, long directoryEnd) throws ZipException {
        if (position == directoryEnd) {
            return;
        }
        require(!startsWith(DIGITAL_SIGNATURE_SIGNATURE, position, directoryEnd), "central directory digital signature");
        throw refusal("central directory holds bytes beyond the declared records");
    }

    private static void requireUniqueNames(List<CentralRecord> centralRecords) throws ZipException {
        require(centralRecords.stream().map(CentralRecord::name).distinct().count() == centralRecords.size(),
                "duplicate entry name");
    }

    private void requireDeclaredSizesWithinLimits(List<CentralRecord> centralRecords, long directoryOffset)
            throws ZipException {
        long declaredTotal = 0;
        for (CentralRecord centralRecord : centralRecords) {
            require(centralRecord.compressedSize() <= directoryOffset, ENTRY_DATA_RUNS_INTO_DIRECTORY);
            require(centralRecord.size() <= maxUncompressedSizeOf(centralRecord),
                    "declared uncompressed entry size over the limit");
            declaredTotal += centralRecord.size();
        }
        require(declaredTotal <= limits.maxUncompressedArchiveSize().applyAsLong(zip.length()),
                "declared uncompressed total size over the limit");
    }

    private long maxUncompressedSizeOf(CentralRecord centralRecord) {
        return limits.maxUncompressedEntrySize().applyAsLong(index(centralRecord.compressedSize()));
    }

    private List<ZipStructure.Entry> walkEntries(List<CentralRecord> centralRecordsByOffset, long directoryOffset)
            throws IOException {
        List<ZipStructure.Entry> entries = new ArrayList<>(centralRecordsByOffset.size());
        long expectedOffset = 0;
        for (CentralRecord centralRecord : centralRecordsByOffset) {
            requireLocalHeaderAt(expectedOffset, centralRecord);
            ZipStructure.Entry entry = verifyEntry(centralRecord, directoryOffset);
            entries.add(entry);
            expectedOffset = entry.localEntryEnd();
        }
        requireNoBytesAfterLastEntry(expectedOffset, directoryOffset);
        return entries;
    }

    private static void requireLocalHeaderAt(long expectedOffset, CentralRecord centralRecord) throws ZipException {
        require(centralRecord.localHeaderOffset() >= expectedOffset, "overlapping entries");
        if (centralRecord.localHeaderOffset() == expectedOffset) {
            return;
        }
        throw refusal(expectedOffset == 0 ? "data before the first entry" : "unaccounted bytes between entries");
    }

    private void requireNoBytesAfterLastEntry(long position, long directoryOffset) throws ZipException {
        if (position == directoryOffset) {
            return;
        }
        require(!startsWith(ARCHIVE_EXTRA_DATA_SIGNATURE, position, directoryOffset), "archive extra data record");
        throw refusal("data between the last entry and the central directory");
    }

    private ZipStructure.Entry verifyEntry(CentralRecord centralRecord, long directoryOffset) throws IOException {
        long header = centralRecord.localHeaderOffset();
        require(header + LOCAL_HEADER_LENGTH <= directoryOffset && i32(header) == LOCAL_HEADER_SIGNATURE,
                NO_LOCAL_HEADER);
        require(u16(header + 6) == centralRecord.flags(),
                "flags differ between local header and central directory record");
        require(u16(header + 8) == centralRecord.method(),
                "compression method differs between local header and central directory record");
        long nameOffset = header + LOCAL_HEADER_LENGTH;
        int nameLength = u16(header + 26);
        int extraLength = u16(header + 28);
        long dataOffset = nameOffset + nameLength + extraLength;
        require(dataOffset <= directoryOffset, ENTRY_DATA_RUNS_INTO_DIRECTORY);
        require(nameLength == centralRecord.nameLength()
                        && sameBytes(nameOffset, centralRecord.nameOffset(), nameLength),
                "entry name differs between local header and central directory record");
        Zip64ExtraField zip64 = findZip64ExtraField(nameOffset + nameLength, extraLength);
        long dataEnd = dataOffset + centralRecord.compressedSize();
        require(dataEnd <= directoryOffset, ENTRY_DATA_RUNS_INTO_DIRECTORY);
        long entryEnd = verifyChecksumAndSizes(centralRecord, header, zip64, dataEnd, directoryOffset);
        requireContentMatches(centralRecord, dataOffset);
        return new ZipStructure.Entry(centralRecord.name(), index(centralRecord.start()), index(centralRecord.end()),
                index(header), index(entryEnd), index(dataOffset), index(dataEnd), centralRecord.size(),
                centralRecord.isDeflated());
    }

    private boolean sameBytes(long firstOffset, long secondOffset, int length) {
        for (int i = 0; i < length; i++) {
            if (zip.byteAt(index(firstOffset + i)) != zip.byteAt(index(secondOffset + i))) {
                return false;
            }
        }
        return true;
    }

    private long verifyChecksumAndSizes(CentralRecord centralRecord, long header, Zip64ExtraField zip64,
                                        long dataEnd, long directoryOffset) throws ZipException {
        require(zip64 == null || !centralRecord.hasDataDescriptor(),
                "data descriptor with a ZIP64 extra field in the local header");
        long crc = u32(header + 14);
        long compressedSize32 = u32(header + 18);
        long size32 = u32(header + 22);
        boolean headerHoldsMarker = compressedSize32 == ZIP64_MARKER_32 || size32 == ZIP64_MARKER_32;
        requireLocalZip64ExtraFieldAsPrescribed(zip64, headerHoldsMarker);
        long size = resolveLocalSize(size32, zip64, 0);
        long compressedSize = resolveLocalSize(compressedSize32, zip64, ZIP64_VALUE_LENGTH);
        boolean matchesCentralRecord = centralRecord.hasValues(crc, compressedSize, size);
        if (!centralRecord.hasDataDescriptor()) {
            require(matchesCentralRecord, LOCAL_VALUES_DIFFER);
            return dataEnd;
        }
        boolean zeroPlaceholders = crc == 0 && compressedSize == 0 && size == 0;
        require(matchesCentralRecord || zeroPlaceholders, LOCAL_VALUES_DIFFER);
        return verifyDataDescriptor(centralRecord, dataEnd, directoryOffset);
    }

    private static void requireLocalZip64ExtraFieldAsPrescribed(Zip64ExtraField zip64, boolean headerHoldsMarker)
            throws ZipException {
        requireZip64ExtraFieldExactlyBehindMarker(zip64, headerHoldsMarker);
        require(zip64 == null || zip64.dataLength() == LOCAL_ZIP64_EXTRA_FIELD_LENGTH,
                ZIP64_EXTRA_FIELD_NOT_AS_PRESCRIBED);
    }

    private long resolveLocalSize(long size32, Zip64ExtraField zip64, int offsetInExtraField) throws ZipException {
        if (zip64 == null) {
            return size32;
        }
        long zip64Size = u64(zip64.dataOffset() + offsetInExtraField);
        require(size32 == ZIP64_MARKER_32 || size32 == zip64Size,
                "size in the local header differs from its ZIP64 value");
        return zip64Size;
    }

    private long verifyDataDescriptor(CentralRecord centralRecord, long position, long directoryOffset)
            throws ZipException {
        require(position + DATA_DESCRIPTOR_FIELDS_LENGTH <= directoryOffset, DATA_DESCRIPTOR_MISSING);
        long fields = i32(position) == DATA_DESCRIPTOR_SIGNATURE ? position + SIGNATURE_LENGTH : position;
        long end = fields + DATA_DESCRIPTOR_FIELDS_LENGTH;
        require(end <= directoryOffset, DATA_DESCRIPTOR_MISSING);
        require(centralRecord.hasValues(u32(fields), u32(fields + 4), u32(fields + 8)),
                "data descriptor differs from central directory record");
        return end;
    }

    private void requireContentMatches(CentralRecord centralRecord, long dataOffset) throws IOException {
        if (centralRecord.isDeflated()) {
            requireDeflatedContentMatches(centralRecord, dataOffset);
        } else {
            requireStoredContentMatches(centralRecord, dataOffset);
        }
    }

    private void requireStoredContentMatches(CentralRecord centralRecord, long dataOffset) throws IOException {
        try (InputStream data = openFileData(centralRecord, dataOffset)) {
            CRC32 crc = new CRC32();
            byte[] buffer = new byte[BUFFER_SIZE];
            long length = 0;
            int read;
            while ((read = data.read(buffer)) != -1) {
                crc.update(buffer, 0, read);
                length += read;
            }
            require(length == centralRecord.size() && crc.getValue() == centralRecord.crc(), CONTENT_MISMATCH);
        }
    }

    private void requireDeflatedContentMatches(CentralRecord centralRecord, long dataOffset) throws IOException {
        require(centralRecord.compressedSize() > 0, DEFLATE_STREAM_UNFINISHED);
        Inflater inflater = new Inflater(true);
        try (InputStream data = openFileData(centralRecord, dataOffset)) {
            CRC32 crc = new CRC32();
            byte[] compressed = new byte[BUFFER_SIZE];
            byte[] inflated = new byte[BUFFER_SIZE];
            long length = 0;
            while (!inflater.finished()) {
                if (inflater.needsInput()) {
                    int read = data.read(compressed);
                    require(read > 0, DEFLATE_STREAM_UNFINISHED);
                    inflater.setInput(compressed, 0, read);
                }
                int count = inflater.inflate(inflated);
                require(!inflater.needsDictionary(), NOT_A_DEFLATE_STREAM);
                length += count;
                require(length <= centralRecord.size(), "entry inflates to more than its declared size");
                crc.update(inflated, 0, count);
            }
            require(inflater.getBytesRead() == centralRecord.compressedSize(),
                    "deflate stream ends before the end of the entry data");
            require(length == centralRecord.size() && crc.getValue() == centralRecord.crc(), CONTENT_MISMATCH);
        } catch (DataFormatException e) {
            throw refusal(NOT_A_DEFLATE_STREAM);
        } finally {
            inflater.end();
        }
    }

    private InputStream openFileData(CentralRecord centralRecord, long dataOffset) throws IOException {
        return zip.openInputStreamAt(index(dataOffset), index(centralRecord.compressedSize()));
    }

    private boolean startsWith(int signature, long position, long limit) {
        return position + SIGNATURE_LENGTH <= limit && i32(position) == signature;
    }

    private int i32(long position) {
        return u16(position) | u16(position + 2) << 16;
    }

    private int u8(long position) {
        return zip.byteAt(index(position)) & 0xff;
    }

    private int u16(long position) {
        return u8(position) | u8(position + 1) << 8;
    }

    private long u32(long position) {
        return i32(position) & 0xffffffffL;
    }

    private long u64(long position) {
        return u32(position) | u32(position + 4) << 32;
    }

    private static int index(long position) {
        return Math.toIntExact(position);
    }

    private static void require(boolean condition, String description) throws ZipException {
        if (!condition) {
            throw refusal(description);
        }
    }

    private static ZipException refusal(String description) {
        return new ZipException(description);
    }

    private record EndRecord(long offset, long directoryEnd, long entryCount, long directoryOffset, long directorySize,
                             boolean zip64) {

        boolean directoryReachesItsEnd() {
            return directoryOffset >= 0 && directoryOffset <= directoryEnd
                    && directorySize == directoryEnd - directoryOffset;
        }
    }

    private record Zip64ExtraField(long dataOffset, int dataLength) {
    }

    private record CentralValues(long size, long compressedSize, long localHeaderOffset) {
    }

    private record CentralRecord(long start, long end, String name, long nameOffset, int nameLength, int flags,
                                 int method, long crc, long compressedSize, long size, long localHeaderOffset) {

        boolean isDeflated() {
            return method == METHOD_DEFLATED;
        }

        boolean hasDataDescriptor() {
            return (flags & FLAG_DATA_DESCRIPTOR) != 0;
        }

        boolean hasValues(long crc, long compressedSize, long size) {
            return this.crc == crc && this.compressedSize == compressedSize && this.size == size;
        }
    }

}
