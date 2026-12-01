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

import ee.openeid.siva.validation.configuration.ZipContainerLimitProperties;
import ee.openeid.siva.validation.security.StrictZipContainerHandler;
import ee.openeid.siva.validation.util.ArrayByteSequence;
import ee.openeid.siva.validation.util.ByteSequence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.Arrays;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZipEntryContentTest {

    private static final byte[] STORED_CONTENT = ascii("stored content");
    private static final byte[] DEFLATED_CONTENT = ascii("deflated content, deflated content, deflated content");
    private static final byte[] DESCRIBED_CONTENT = ascii("described content, described content, described content");

    private final StrictZipContainerHandler handler = new StrictZipContainerHandler(new ZipContainerLimitProperties());

    @Test
    void contentOfEveryKindOfEntryIsReturnedExactly() throws IOException {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("stored.txt", STORED_CONTENT);
        zip.deflated("deflated.txt", DEFLATED_CONTENT);
        zip.stored("empty.txt", new byte[0]);
        zip.deflated("empty-deflated.txt", new byte[0]);
        ByteSequence archive = new ArrayByteSequence(zip.build());
        ZipStructure structure = handler.scanArchive(archive);

        assertThat(ZipEntryContent.read(archive, entry(structure, "stored.txt"))).isEqualTo(STORED_CONTENT);
        assertThat(ZipEntryContent.read(archive, entry(structure, "deflated.txt"))).isEqualTo(DEFLATED_CONTENT);
        assertThat(ZipEntryContent.read(archive, entry(structure, "empty.txt"))).isEmpty();
        assertThat(ZipEntryContent.read(archive, entry(structure, "empty-deflated.txt"))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void contentOfAnEntryWithADataDescriptorIsReturnedExactly(boolean descriptorWithSignature) throws IOException {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("stored.txt", STORED_CONTENT);
        zip.deflated("described.txt", DESCRIBED_CONTENT).dataDescriptor(descriptorWithSignature);
        ByteSequence archive = new ArrayByteSequence(zip.build());
        ZipStructure structure = handler.scanArchive(archive);

        assertThat(ZipEntryContent.read(archive, entry(structure, "described.txt"))).isEqualTo(DESCRIBED_CONTENT);
    }

    @Test
    void archiveCutAfterTheScanGivesAnIoException() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("stored.txt", STORED_CONTENT);
        zip.deflated("deflated.txt", DEFLATED_CONTENT);
        byte[] bytes = zip.build();
        ZipStructure structure = handler.scanArchive(new ArrayByteSequence(bytes));
        ZipStructure.Entry deflated = entry(structure, "deflated.txt");
        ByteSequence cutInsideTheData = new ArrayByteSequence(Arrays.copyOf(bytes, deflated.fileDataOffset() + 3));

        assertThatThrownBy(() -> ZipEntryContent.read(cutInsideTheData, deflated)).isInstanceOf(IOException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"stored.txt", "deflated.txt"})
    void entryRecordDeclaringMoreThanItsDataHoldsGivesAnIoException(String name) {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("stored.txt", STORED_CONTENT);
        zip.deflated("deflated.txt", DEFLATED_CONTENT);
        ByteSequence archive = new ArrayByteSequence(zip.build());
        ZipStructure.Entry scanned = entry(handler.scanArchive(archive), name);
        ZipStructure.Entry declaringMore = new ZipStructure.Entry(scanned.name(), scanned.centralHeaderOffset(),
                scanned.centralHeaderEnd(), scanned.localHeaderOffset(), scanned.localEntryEnd(),
                scanned.fileDataOffset(), scanned.fileDataEnd(), scanned.uncompressedSize() + 1, scanned.deflated());

        assertThatThrownBy(() -> ZipEntryContent.read(archive, declaringMore)).isInstanceOf(IOException.class);
    }

    private static ZipStructure.Entry entry(ZipStructure structure, String name) {
        return structure.entries().stream()
                .filter(entry -> entry.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

}
