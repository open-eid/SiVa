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

import ee.openeid.siva.validation.annotations.DataSizeMax;
import ee.openeid.siva.validation.annotations.DataSizeMin;
import ee.openeid.siva.validation.security.StrictZipContainerHandler;
import ee.openeid.siva.validation.security.StrictZipContainerHandlerProperties;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "siva.zip-container")
public class ZipContainerLimitProperties implements StrictZipContainerHandlerProperties {

    @Min(1)
    private int maxAllowedEntries = 1000;

    @DataSizeMin(0)
    private DataSize archiveThreshold = DataSize.ofMegabytes(1);

    @Min(1)
    @Max(StrictZipContainerHandler.MAX_ARCHIVE_COMPRESSION_RATIO)
    private long maxArchiveCompressionRatio = 100;

    @DataSizeMin(1)
    private DataSize archiveDecompressionLimit = DataSize.ofMegabytes(100);

    @DataSizeMin(0)
    private DataSize entryThreshold = DataSize.ofMegabytes(1);

    @Min(1)
    private long maxEntryCompressionRatio = 100;

    @DataSizeMin(1)
    @DataSizeMax(StrictZipContainerHandler.MAX_ENTRY_DECOMPRESSION_LIMIT)
    private DataSize entryDecompressionLimit = DataSize.ofMegabytes(100);

    @Override
    public int maxAllowedEntries() {
        return maxAllowedEntries;
    }

    @Override
    public long archiveThreshold() {
        return archiveThreshold.toBytes();
    }

    @Override
    public long maxArchiveCompressionRatio() {
        return maxArchiveCompressionRatio;
    }

    @Override
    public long archiveDecompressionLimit() {
        return archiveDecompressionLimit.toBytes();
    }

    @Override
    public long entryThreshold() {
        return entryThreshold.toBytes();
    }

    @Override
    public long maxEntryCompressionRatio() {
        return maxEntryCompressionRatio;
    }

    @Override
    public long entryDecompressionLimit() {
        return entryDecompressionLimit.toBytes();
    }

}
