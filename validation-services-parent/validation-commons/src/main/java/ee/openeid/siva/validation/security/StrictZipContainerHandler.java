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

import ee.openeid.siva.validation.security.zip.StrictZipScan;
import ee.openeid.siva.validation.security.zip.ZipLimits;
import ee.openeid.siva.validation.security.zip.ZipStructure;
import ee.openeid.siva.validation.util.ArrayByteSequence;
import ee.openeid.siva.validation.util.ByteSequence;
import eu.europa.esig.dss.asic.common.ContainerEntryDocument;
import eu.europa.esig.dss.asic.common.SecureContainerHandler;
import eu.europa.esig.dss.asic.common.ZipContainerHandler;
import eu.europa.esig.dss.model.DSSDocument;
import eu.europa.esig.dss.model.DSSException;
import eu.europa.esig.dss.model.InMemoryDocument;
import eu.europa.esig.dss.spi.exception.IllegalInputException;

import java.io.IOException;
import java.io.InputStream;
import java.util.Date;
import java.util.List;
import java.util.zip.ZipException;

public class StrictZipContainerHandler implements ZipContainerHandler {

    private static final String REFUSAL_PREFIX = "ZIP container refused: ";
    private static final String UNSUPPORTED_DOCUMENT_KIND = "unsupported document kind";
    private static final String ARCHIVE_COULD_NOT_BE_READ = "archive could not be read";

    public static final long MAX_ARCHIVE_COMPRESSION_RATIO = Long.MAX_VALUE / Integer.MAX_VALUE;
    public static final long MAX_ENTRY_DECOMPRESSION_LIMIT = Integer.MAX_VALUE - 8;

    private final int maxAllowedEntries;
    private final long archiveThreshold;
    private final long maxArchiveCompressionRatio;
    private final long archiveDecompressionLimit;
    private final long entryThreshold;
    private final long maxEntryCompressionRatio;
    private final long entryDecompressionLimit;
    private final ZipLimits scanLimits;

    public StrictZipContainerHandler(StrictZipContainerHandlerProperties properties) {
        maxAllowedEntries = properties.maxAllowedEntries();
        archiveThreshold = properties.archiveThreshold();
        maxArchiveCompressionRatio = properties.maxArchiveCompressionRatio();
        archiveDecompressionLimit = properties.archiveDecompressionLimit();
        entryThreshold = properties.entryThreshold();
        maxEntryCompressionRatio = properties.maxEntryCompressionRatio();
        entryDecompressionLimit = properties.entryDecompressionLimit();
        requireValidLimits();
        scanLimits = new ZipLimits(
                maxAllowedEntries,
                this::maxUncompressedArchiveSize,
                this::maxUncompressedEntrySize
        );
    }

    @Override
    public List<String> extractEntryNames(DSSDocument zipArchive) {
        return entryNames(scanArchive(zipArchive));
    }

    @Override
    public List<DSSDocument> extractContainerContent(DSSDocument zipArchive) {
        List<String> scannedNames = entryNames(scanArchive(zipArchive));
        List<DSSDocument> extractedEntries = extractContent(zipArchive);
        requireSameEntries(scannedNames, extractedEntries.stream().map(DSSDocument::getName).toList());
        return extractedEntries;
    }

    @Override
    public DSSDocument createZipArchive(List<DSSDocument> containerEntries, Date creationTime, String zipComment) {
        return newSecureContainerHandler().createZipArchive(containerEntries, creationTime, zipComment);
    }

    public ZipStructure scanArchive(DSSDocument zipArchive) {
        return scanArchive(toByteSequence(zipArchive));
    }

    public ZipStructure scanArchive(ByteSequence zipArchive) {
        try {
            return StrictZipScan.scan(zipArchive, scanLimits);
        } catch (ZipException e) {
            throw new DSSException(REFUSAL_PREFIX + e.getMessage(), e);
        } catch (IOException e) {
            throw new DSSException(REFUSAL_PREFIX + ARCHIVE_COULD_NOT_BE_READ, e);
        }
    }

    ZipContainerHandler newSecureContainerHandler() {
        SecureContainerHandler secureContainerHandler = new SecureContainerHandler();
        secureContainerHandler.setMaxAllowedFilesAmount(maxAllowedEntries);
        secureContainerHandler.setThreshold(archiveThreshold);
        secureContainerHandler.setMaxCompressionRatio(maxArchiveCompressionRatio);
        return secureContainerHandler;
    }

    private List<DSSDocument> extractContent(DSSDocument zipArchive) {
        try {
            return newSecureContainerHandler().extractContainerContent(zipArchive);
        } catch (IllegalInputException | IllegalArgumentException | DSSException e) {
            throw new DSSException(REFUSAL_PREFIX + "DSS extraction failed", e);
        }
    }

    private static ByteSequence toByteSequence(DSSDocument zipArchive) {
        if (zipArchive instanceof InMemoryDocument inMemoryDocument) {
            return new ArrayByteSequence(requireBytes(inMemoryDocument));
        }
        if (zipArchive instanceof ContainerEntryDocument containerEntryDocument) {
            return new ArrayByteSequence(readAllBytes(containerEntryDocument));
        }
        throw refusal(UNSUPPORTED_DOCUMENT_KIND);
    }

    private static byte[] requireBytes(InMemoryDocument inMemoryDocument) {
        byte[] bytes = inMemoryDocument.getBytes();
        if (bytes == null) {
            throw refusal(UNSUPPORTED_DOCUMENT_KIND);
        }
        return bytes;
    }

    private static byte[] readAllBytes(ContainerEntryDocument containerEntryDocument) {
        try (InputStream stream = openStream(containerEntryDocument)) {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new DSSException(REFUSAL_PREFIX + ARCHIVE_COULD_NOT_BE_READ, e);
        }
    }

    private static InputStream openStream(ContainerEntryDocument containerEntryDocument) {
        InputStream stream;
        try {
            stream = containerEntryDocument.openStream();
        } catch (UnsupportedOperationException | NullPointerException e) {
            throw new DSSException(REFUSAL_PREFIX + UNSUPPORTED_DOCUMENT_KIND, e);
        }
        if (stream == null) {
            throw refusal(UNSUPPORTED_DOCUMENT_KIND);
        }
        return stream;
    }

    private void requireValidLimits() {
        requireLimit(maxAllowedEntries > 0, "maxAllowedEntries must be positive");
        requireLimit(archiveThreshold >= 0, "archiveThreshold must not be negative");
        requireLimit(maxArchiveCompressionRatio > 0, "maxArchiveCompressionRatio must be positive");
        requireLimit(maxArchiveCompressionRatio <= MAX_ARCHIVE_COMPRESSION_RATIO,
                "maxArchiveCompressionRatio must not be above " + MAX_ARCHIVE_COMPRESSION_RATIO);
        requireLimit(archiveDecompressionLimit > 0, "archiveDecompressionLimit must be positive");
        requireLimit(entryThreshold >= 0, "entryThreshold must not be negative");
        requireLimit(maxEntryCompressionRatio > 0, "maxEntryCompressionRatio must be positive");
        requireLimit(entryDecompressionLimit > 0, "entryDecompressionLimit must be positive");
        requireLimit(entryDecompressionLimit <= MAX_ENTRY_DECOMPRESSION_LIMIT,
                "entryDecompressionLimit must not be above " + MAX_ENTRY_DECOMPRESSION_LIMIT);
    }

    private static void requireLimit(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    private static List<String> entryNames(ZipStructure structure) {
        return structure.entries().stream().map(ZipStructure.Entry::name).toList();
    }

    private long maxUncompressedArchiveSize(int archiveSize) {
        long ratioLimit = saturatingMultiply(archiveSize, maxArchiveCompressionRatio);
        return Math.min(Math.max(archiveThreshold, ratioLimit), archiveDecompressionLimit);
    }

    private long maxUncompressedEntrySize(int compressedSize) {
        long ratioLimit = saturatingMultiply(compressedSize, maxEntryCompressionRatio);
        return Math.min(Math.max(entryThreshold, ratioLimit), entryDecompressionLimit);
    }

    private static long saturatingMultiply(long first, long second) {
        try {
            return Math.multiplyExact(first, second);
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    private static void requireSameEntries(List<String> scannedNames, List<String> extractedNames) {
        if (!scannedNames.equals(extractedNames)) {
            throw refusal("entries extracted by DSS differ from the entries of the strict check");
        }
    }

    private static DSSException refusal(String description) {
        return new DSSException(REFUSAL_PREFIX + description);
    }

}
