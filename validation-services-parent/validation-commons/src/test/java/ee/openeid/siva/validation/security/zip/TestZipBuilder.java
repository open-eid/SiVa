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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Writes a ZIP archive record by record. Without further calls the result is a valid archive; every header field
 * can be overridden separately for the local header and the central directory record of an entry.
 */
public final class TestZipBuilder {

    public static final int LOCAL_HEADER_SIGNATURE = 0x04034b50;
    public static final int CENTRAL_RECORD_SIGNATURE = 0x02014b50;
    public static final int END_RECORD_SIGNATURE = 0x06054b50;
    public static final int DATA_DESCRIPTOR_SIGNATURE = 0x08074b50;
    public static final int ZIP64_END_RECORD_SIGNATURE = 0x06064b50;
    public static final int ZIP64_LOCATOR_SIGNATURE = 0x07064b50;

    public static final int METHOD_STORED = 0;
    public static final int METHOD_DEFLATED = 8;
    public static final int FLAG_DATA_DESCRIPTOR = 0x0008;
    public static final int FLAG_UTF8_NAME = 0x0800;
    public static final int EXTRA_FIELD_ZIP64 = 0x0001;
    public static final int ZIP64_MARKER_16 = 0xFFFF;
    public static final long ZIP64_MARKER_32 = 0xFFFFFFFFL;

    private static final int VERSION = 20;
    private static final int ZIP64_VERSION = 45;
    private static final int ZIP64_END_RECORD_SIZE_FIELD = 44;
    private static final int DOS_TIME_NOON = 12 << 11;
    private static final int DOS_DATE_2026_01_01 = (2026 - 1980) << 9 | 1 << 5 | 1;
    private static final byte[] NO_BYTES = new byte[0];

    private final List<Entry> entries = new ArrayList<>();
    private final EndRecord endRecord = new EndRecord();
    private List<Entry> centralOrder;
    private byte[] comment = NO_BYTES;
    private byte[] bytesBeforeFirstEntry = NO_BYTES;
    private byte[] bytesAfterLastEntry = NO_BYTES;
    private byte[] bytesInsideCentralDirectory = NO_BYTES;
    private Zip64EndRecord zip64EndRecord;
    private byte[] bytesBeforeZip64EndRecord = NO_BYTES;
    private byte[] bytesBeforeZip64Locator = NO_BYTES;
    private byte[] bytesBeforeEndRecord = NO_BYTES;
    private byte[] bytesAfterEndRecord = NO_BYTES;

    public Entry stored(String name, byte[] content) {
        return add(new Entry(name, METHOD_STORED, content, content));
    }

    public Entry deflated(String name, byte[] content) {
        return add(new Entry(name, METHOD_DEFLATED, content, deflate(content)));
    }

    public Entry directory(String name) {
        return stored(name, NO_BYTES);
    }

    private Entry add(Entry entry) {
        entries.add(entry);
        return entry;
    }

    public TestZipBuilder centralOrder(Entry... order) {
        this.centralOrder = List.of(order);
        return this;
    }

    public TestZipBuilder comment(byte[] comment) {
        this.comment = comment;
        return this;
    }

    public EndRecord endRecord() {
        return endRecord;
    }

    /**
     * Adds a ZIP64 end record and its locator between the central directory and the end record. The two entry
     * counts, the directory size and the directory offset of the end record then hold their marker values unless
     * set otherwise.
     */
    public Zip64EndRecord zip64EndRecord() {
        if (zip64EndRecord == null) {
            zip64EndRecord = new Zip64EndRecord();
        }
        return zip64EndRecord;
    }

    public TestZipBuilder bytesBeforeFirstEntry(byte[] bytes) {
        this.bytesBeforeFirstEntry = bytes;
        return this;
    }

    public TestZipBuilder bytesAfterLastEntry(byte[] bytes) {
        this.bytesAfterLastEntry = bytes;
        return this;
    }

    /** Placed after the last central directory record and counted in the declared directory size. */
    public TestZipBuilder bytesInsideCentralDirectory(byte[] bytes) {
        this.bytesInsideCentralDirectory = bytes;
        return this;
    }

    /** Placed between the central directory and the ZIP64 end record, outside the declared directory size. */
    public TestZipBuilder bytesBeforeZip64EndRecord(byte[] bytes) {
        this.bytesBeforeZip64EndRecord = bytes;
        return this;
    }

    public TestZipBuilder bytesBeforeZip64Locator(byte[] bytes) {
        this.bytesBeforeZip64Locator = bytes;
        return this;
    }

    /** Placed immediately in front of the end record, outside the declared directory size. */
    public TestZipBuilder bytesBeforeEndRecord(byte[] bytes) {
        this.bytesBeforeEndRecord = bytes;
        return this;
    }

    public TestZipBuilder bytesAfterEndRecord(byte[] bytes) {
        this.bytesAfterEndRecord = bytes;
        return this;
    }

    public byte[] build() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Map<Entry, Long> localHeaderOffsets = writePhysicalArea(out);
        long directoryOffset = out.size();
        List<Entry> listedEntries = listedEntries();
        for (Entry entry : listedEntries) {
            writeCentralRecord(out, entry.central, localHeaderOffsets.get(entry));
        }
        writeBytes(out, bytesInsideCentralDirectory);
        long directorySize = out.size() - directoryOffset;
        if (zip64EndRecord != null) {
            writeZip64EndRecords(out, listedEntries.size(), directorySize, directoryOffset);
        }
        writeBytes(out, bytesBeforeEndRecord);
        writeEndRecord(out, listedEntries.size(), directorySize, directoryOffset);
        writeBytes(out, bytesAfterEndRecord);
        return out.toByteArray();
    }

    private Map<Entry, Long> writePhysicalArea(ByteArrayOutputStream out) {
        Map<Entry, Long> localHeaderOffsets = new IdentityHashMap<>();
        writeBytes(out, bytesBeforeFirstEntry);
        for (Entry entry : entries) {
            writeBytes(out, entry.bytesBefore);
            localHeaderOffsets.put(entry, (long) out.size());
            if (!entry.omittedFromPhysicalArea) {
                writeLocalEntry(out, entry);
            }
        }
        writeBytes(out, bytesAfterLastEntry);
        return localHeaderOffsets;
    }

    private List<Entry> listedEntries() {
        List<Entry> order = centralOrder != null ? centralOrder : entries;
        return order.stream().filter(entry -> !entry.omittedFromCentralDirectory).toList();
    }

    private static void writeLocalEntry(ByteArrayOutputStream out, Entry entry) {
        Header header = entry.local;
        writeInt(out, header.signature != null ? header.signature : LOCAL_HEADER_SIGNATURE);
        writeShort(out, VERSION);
        writeShort(out, header.flags);
        writeShort(out, header.method);
        writeShort(out, header.time);
        writeShort(out, header.date);
        writeInt(out, header.crc);
        writeInt(out, header.compressedSize);
        writeInt(out, header.uncompressedSize);
        writeShort(out, header.nameLength != null ? header.nameLength : header.name.length);
        writeShort(out, header.extraLength != null ? header.extraLength : header.extra.length);
        writeBytes(out, header.name);
        writeBytes(out, header.extra);
        writeBytes(out, entry.data);
        if (entry.descriptor != null) {
            writeDescriptor(out, entry.descriptor);
        }
    }

    private static void writeDescriptor(ByteArrayOutputStream out, Descriptor descriptor) {
        if (descriptor.withSignature) {
            writeInt(out, DATA_DESCRIPTOR_SIGNATURE);
        }
        writeInt(out, descriptor.crc);
        if (descriptor.eightByteSizes) {
            writeLong(out, descriptor.compressedSize);
            writeLong(out, descriptor.uncompressedSize);
        } else {
            writeInt(out, descriptor.compressedSize);
            writeInt(out, descriptor.uncompressedSize);
        }
    }

    private static void writeCentralRecord(ByteArrayOutputStream out, Header header, long actualLocalHeaderOffset) {
        writeInt(out, header.signature != null ? header.signature : CENTRAL_RECORD_SIGNATURE);
        writeShort(out, VERSION);
        writeShort(out, VERSION);
        writeShort(out, header.flags);
        writeShort(out, header.method);
        writeShort(out, header.time);
        writeShort(out, header.date);
        writeInt(out, header.crc);
        writeInt(out, header.compressedSize);
        writeInt(out, header.uncompressedSize);
        writeShort(out, header.nameLength != null ? header.nameLength : header.name.length);
        writeShort(out, header.extraLength != null ? header.extraLength : header.extra.length);
        writeShort(out, header.commentLength != null ? header.commentLength : header.comment.length);
        writeShort(out, header.diskNumber);
        writeShort(out, 0);
        writeInt(out, 0);
        writeInt(out, header.localHeaderOffset != null ? header.localHeaderOffset : actualLocalHeaderOffset);
        writeBytes(out, header.name);
        writeBytes(out, header.extra);
        writeBytes(out, header.comment);
    }

    private void writeZip64EndRecords(ByteArrayOutputStream out, int entryCount, long directorySize,
                                      long directoryOffset) {
        Zip64EndRecord record = zip64EndRecord;
        writeBytes(out, bytesBeforeZip64EndRecord);
        long recordOffset = out.size();
        writeInt(out, ZIP64_END_RECORD_SIGNATURE);
        writeLong(out, record.recordSize);
        writeShort(out, ZIP64_VERSION);
        writeShort(out, ZIP64_VERSION);
        writeInt(out, record.diskNumber);
        writeInt(out, record.directoryDiskNumber);
        writeLong(out, record.entriesOnDisk != null ? record.entriesOnDisk : entryCount);
        writeLong(out, record.totalEntries != null ? record.totalEntries : entryCount);
        writeLong(out, record.directorySize != null ? record.directorySize : directorySize);
        writeLong(out, record.directoryOffset != null ? record.directoryOffset : directoryOffset);
        writeBytes(out, record.extensibleData);
        writeBytes(out, bytesBeforeZip64Locator);
        writeInt(out, ZIP64_LOCATOR_SIGNATURE);
        writeInt(out, record.locatorDiskNumber);
        writeLong(out, record.locatorOffset != null ? record.locatorOffset : recordOffset);
        writeInt(out, record.totalDisks);
    }

    private void writeEndRecord(ByteArrayOutputStream out, int entryCount, long directorySize, long directoryOffset) {
        writeInt(out, END_RECORD_SIGNATURE);
        writeShort(out, endRecord.diskNumber);
        writeShort(out, endRecord.directoryDiskNumber);
        writeShort(out, (int) endRecordValue(
                endRecord.entriesOnDisk, endRecord.realEntriesOnDisk, ZIP64_MARKER_16, entryCount));
        writeShort(out, (int) endRecordValue(
                endRecord.totalEntries, endRecord.realTotalEntries, ZIP64_MARKER_16, entryCount));
        writeInt(out, endRecordValue(
                endRecord.directorySize, endRecord.realDirectorySize, ZIP64_MARKER_32, directorySize));
        writeInt(out, endRecordValue(
                endRecord.directoryOffset, endRecord.realDirectoryOffset, ZIP64_MARKER_32, directoryOffset));
        writeShort(out, endRecord.commentLength != null ? endRecord.commentLength : comment.length);
        writeBytes(out, comment);
    }

    private long endRecordValue(Number override, boolean real, long marker, long computed) {
        if (override != null) {
            return override.longValue();
        }
        return zip64EndRecord != null && !real ? marker : computed;
    }

    public static byte[] deflate(byte[] content) {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try {
            deflater.setInput(content);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            while (!deflater.finished()) {
                out.write(buffer, 0, deflater.deflate(buffer));
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    public static long crc32(byte[] content) {
        CRC32 crc = new CRC32();
        crc.update(content);
        return crc.getValue();
    }

    public static byte[] extraField(int headerId, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeShort(out, headerId);
        writeShort(out, data.length);
        writeBytes(out, data);
        return out.toByteArray();
    }

    public static byte[] zip64ExtraField(long... values) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (long value : values) {
            writeLong(data, value);
        }
        return extraField(EXTRA_FIELD_ZIP64, data.toByteArray());
    }

    public static byte[] littleEndianInt(long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeInt(out, value);
        return out.toByteArray();
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write(value);
        out.write(value >>> 8);
    }

    private static void writeInt(ByteArrayOutputStream out, long value) {
        writeShort(out, (int) value);
        writeShort(out, (int) (value >>> 16));
    }

    private static void writeLong(ByteArrayOutputStream out, long value) {
        writeInt(out, value);
        writeInt(out, value >>> 32);
    }

    private static void writeBytes(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }

    public static final class Entry {

        private final Header local;
        private final Header central;
        private byte[] data;
        private Descriptor descriptor;
        private byte[] bytesBefore = NO_BYTES;
        private boolean omittedFromCentralDirectory;
        private boolean omittedFromPhysicalArea;

        private Entry(String name, int method, byte[] content, byte[] data) {
            byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
            long crc = crc32(content);
            this.local = new Header(nameBytes, method, crc, data.length, content.length);
            this.central = new Header(nameBytes, method, crc, data.length, content.length);
            this.data = data;
        }

        public Header local() {
            return local;
        }

        public Header central() {
            return central;
        }

        public Entry flags(int flags) {
            local.flags(flags);
            central.flags(flags);
            return this;
        }

        public Entry method(int method) {
            local.method(method);
            central.method(method);
            return this;
        }

        public Entry crc(long crc) {
            local.crc(crc);
            central.crc(crc);
            return this;
        }

        public Entry compressedSize(long compressedSize) {
            local.compressedSize(compressedSize);
            central.compressedSize(compressedSize);
            return this;
        }

        public Entry uncompressedSize(long uncompressedSize) {
            local.uncompressedSize(uncompressedSize);
            central.uncompressedSize(uncompressedSize);
            return this;
        }

        public Entry name(byte[] name) {
            local.name(name);
            central.name(name);
            return this;
        }

        public Entry extra(byte[] extra) {
            local.extra(extra);
            central.extra(extra);
            return this;
        }

        /** Replaces the raw bytes of the entry data area and declares their length as the compressed size. */
        public Entry data(byte[] data) {
            this.data = data;
            return compressedSize(data.length);
        }

        /** Replaces the raw bytes of the entry data area and leaves every header as it is. */
        public Entry dataWithoutHeaderUpdate(byte[] data) {
            this.data = data;
            return this;
        }

        /** Data descriptor with the real values; the local header holds zero placeholders. */
        public Entry dataDescriptor(boolean withSignature) {
            dataDescriptorWithLocalValues(withSignature);
            local.crc(0).compressedSize(0).uncompressedSize(0);
            return this;
        }

        /** Data descriptor with the real values; the local header keeps the real values as well. */
        public Entry dataDescriptorWithLocalValues(boolean withSignature) {
            descriptor = new Descriptor(withSignature, central.crc, central.compressedSize, central.uncompressedSize);
            return flags(central.flags | FLAG_DATA_DESCRIPTOR);
        }

        public Descriptor descriptor() {
            return descriptor;
        }

        public Entry withoutDescriptorBytes() {
            descriptor = null;
            return this;
        }

        public Entry bytesBefore(byte[] bytes) {
            this.bytesBefore = bytes;
            return this;
        }

        public Entry omitFromCentralDirectory() {
            this.omittedFromCentralDirectory = true;
            return this;
        }

        public Entry omitFromPhysicalArea() {
            this.omittedFromPhysicalArea = true;
            return this;
        }
    }

    public static final class Header {

        private Integer signature;
        private int flags;
        private int method;
        private int time = DOS_TIME_NOON;
        private int date = DOS_DATE_2026_01_01;
        private long crc;
        private long compressedSize;
        private long uncompressedSize;
        private byte[] name;
        private byte[] extra = NO_BYTES;
        private byte[] comment = NO_BYTES;
        private Integer nameLength;
        private Integer extraLength;
        private Integer commentLength;
        private int diskNumber;
        private Long localHeaderOffset;

        private Header(byte[] name, int method, long crc, long compressedSize, long uncompressedSize) {
            this.name = name;
            this.method = method;
            this.crc = crc;
            this.compressedSize = compressedSize;
            this.uncompressedSize = uncompressedSize;
        }

        public Header signature(int signature) {
            this.signature = signature;
            return this;
        }

        public Header flags(int flags) {
            this.flags = flags;
            return this;
        }

        public Header method(int method) {
            this.method = method;
            return this;
        }

        public Header time(int time) {
            this.time = time;
            return this;
        }

        public Header date(int date) {
            this.date = date;
            return this;
        }

        public Header crc(long crc) {
            this.crc = crc;
            return this;
        }

        public Header compressedSize(long compressedSize) {
            this.compressedSize = compressedSize;
            return this;
        }

        public Header uncompressedSize(long uncompressedSize) {
            this.uncompressedSize = uncompressedSize;
            return this;
        }

        public Header name(byte[] name) {
            this.name = name;
            return this;
        }

        public Header extra(byte[] extra) {
            this.extra = extra;
            return this;
        }

        public Header nameLength(int nameLength) {
            this.nameLength = nameLength;
            return this;
        }

        public Header extraLength(int extraLength) {
            this.extraLength = extraLength;
            return this;
        }

        /** Central directory record only. */
        public Header comment(byte[] comment) {
            this.comment = comment;
            return this;
        }

        /** Central directory record only. */
        public Header commentLength(int commentLength) {
            this.commentLength = commentLength;
            return this;
        }

        /** Central directory record only. */
        public Header diskNumber(int diskNumber) {
            this.diskNumber = diskNumber;
            return this;
        }

        /** Central directory record only. */
        public Header localHeaderOffset(long localHeaderOffset) {
            this.localHeaderOffset = localHeaderOffset;
            return this;
        }
    }

    public static final class Descriptor {

        private final boolean withSignature;
        private long crc;
        private long compressedSize;
        private long uncompressedSize;
        private boolean eightByteSizes;

        private Descriptor(boolean withSignature, long crc, long compressedSize, long uncompressedSize) {
            this.withSignature = withSignature;
            this.crc = crc;
            this.compressedSize = compressedSize;
            this.uncompressedSize = uncompressedSize;
        }

        public Descriptor crc(long crc) {
            this.crc = crc;
            return this;
        }

        public Descriptor compressedSize(long compressedSize) {
            this.compressedSize = compressedSize;
            return this;
        }

        public Descriptor uncompressedSize(long uncompressedSize) {
            this.uncompressedSize = uncompressedSize;
            return this;
        }

        public Descriptor eightByteSizes() {
            this.eightByteSizes = true;
            return this;
        }
    }

    public static final class EndRecord {

        private int diskNumber;
        private int directoryDiskNumber;
        private Integer entriesOnDisk;
        private Integer totalEntries;
        private Long directorySize;
        private Long directoryOffset;
        private Integer commentLength;
        private boolean realEntriesOnDisk;
        private boolean realTotalEntries;
        private boolean realDirectorySize;
        private boolean realDirectoryOffset;

        private EndRecord() {
        }

        public EndRecord diskNumber(int diskNumber) {
            this.diskNumber = diskNumber;
            return this;
        }

        public EndRecord directoryDiskNumber(int directoryDiskNumber) {
            this.directoryDiskNumber = directoryDiskNumber;
            return this;
        }

        public EndRecord entriesOnDisk(int entriesOnDisk) {
            this.entriesOnDisk = entriesOnDisk;
            return this;
        }

        public EndRecord totalEntries(int totalEntries) {
            this.totalEntries = totalEntries;
            return this;
        }

        public EndRecord directorySize(long directorySize) {
            this.directorySize = directorySize;
            return this;
        }

        public EndRecord directoryOffset(long directoryOffset) {
            this.directoryOffset = directoryOffset;
            return this;
        }

        public EndRecord commentLength(int commentLength) {
            this.commentLength = commentLength;
            return this;
        }

        /** Next to a ZIP64 end record: the computed value instead of the marker value. */
        public EndRecord realEntriesOnDisk() {
            this.realEntriesOnDisk = true;
            return this;
        }

        /** Next to a ZIP64 end record: the computed value instead of the marker value. */
        public EndRecord realTotalEntries() {
            this.realTotalEntries = true;
            return this;
        }

        /** Next to a ZIP64 end record: the computed value instead of the marker value. */
        public EndRecord realDirectorySize() {
            this.realDirectorySize = true;
            return this;
        }

        /** Next to a ZIP64 end record: the computed value instead of the marker value. */
        public EndRecord realDirectoryOffset() {
            this.realDirectoryOffset = true;
            return this;
        }
    }

    public static final class Zip64EndRecord {

        private long recordSize = ZIP64_END_RECORD_SIZE_FIELD;
        private long diskNumber;
        private long directoryDiskNumber;
        private Long entriesOnDisk;
        private Long totalEntries;
        private Long directorySize;
        private Long directoryOffset;
        private byte[] extensibleData = NO_BYTES;
        private long locatorDiskNumber;
        private Long locatorOffset;
        private long totalDisks = 1;

        private Zip64EndRecord() {
        }

        /** The size field of the record, which counts the bytes behind it. */
        public Zip64EndRecord recordSize(long recordSize) {
            this.recordSize = recordSize;
            return this;
        }

        public Zip64EndRecord diskNumber(long diskNumber) {
            this.diskNumber = diskNumber;
            return this;
        }

        public Zip64EndRecord directoryDiskNumber(long directoryDiskNumber) {
            this.directoryDiskNumber = directoryDiskNumber;
            return this;
        }

        public Zip64EndRecord entriesOnDisk(long entriesOnDisk) {
            this.entriesOnDisk = entriesOnDisk;
            return this;
        }

        public Zip64EndRecord totalEntries(long totalEntries) {
            this.totalEntries = totalEntries;
            return this;
        }

        public Zip64EndRecord directorySize(long directorySize) {
            this.directorySize = directorySize;
            return this;
        }

        public Zip64EndRecord directoryOffset(long directoryOffset) {
            this.directoryOffset = directoryOffset;
            return this;
        }

        /** Appended to the record without changing its size field. */
        public Zip64EndRecord extensibleData(byte[] extensibleData) {
            this.extensibleData = extensibleData;
            return this;
        }

        public Zip64EndRecord locatorDiskNumber(long locatorDiskNumber) {
            this.locatorDiskNumber = locatorDiskNumber;
            return this;
        }

        public Zip64EndRecord locatorOffset(long locatorOffset) {
            this.locatorOffset = locatorOffset;
            return this;
        }

        public Zip64EndRecord totalDisks(long totalDisks) {
            this.totalDisks = totalDisks;
            return this;
        }
    }
}
