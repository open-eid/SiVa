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

import org.junit.jupiter.api.Test;

import java.util.function.IntToLongFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZipLimitsTest {

    @Test
    void nullArchiveSizeFunctionIsRefusedAtCreation() {
        assertThatThrownBy(() -> new ZipLimits(1000, null, size -> 0))
                .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void nullEntrySizeFunctionIsRefusedAtCreation() {
        assertThatThrownBy(() -> new ZipLimits(1000, size -> 0, null))
                .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void valuesAreTakenAsGiven() {
        IntToLongFunction archiveSizeFunction = size -> 0;
        IntToLongFunction entrySizeFunction = size -> 0;

        for (int maxEntries : new int[] {0, -1, Integer.MIN_VALUE}) {
            ZipLimits limits = new ZipLimits(maxEntries, archiveSizeFunction, entrySizeFunction);

            assertThat(limits.maxEntries()).isEqualTo(maxEntries);
            assertThat(limits.maxUncompressedArchiveSize()).isSameAs(archiveSizeFunction);
            assertThat(limits.maxUncompressedEntrySize()).isSameAs(entrySizeFunction);
        }
    }
}
