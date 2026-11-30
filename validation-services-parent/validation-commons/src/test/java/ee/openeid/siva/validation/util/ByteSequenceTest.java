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

package ee.openeid.siva.validation.util;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ByteSequenceTest {

    private static final byte[] BYTES = {0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, (byte) 0xF9, (byte) 0xFA};

    private final ByteSequence sequence = new ByteSequence() {

        @Override
        public int length() {
            return BYTES.length;
        }

        @Override
        public byte byteAt(int index) {
            return index >= 0 && index < BYTES.length ? BYTES[index] : 0x55;
        }
    };

    @Test
    void getBytesFillsTheRemainingSpaceOfAByteBuffer() {
        ByteBuffer destination = ByteBuffer.allocate(4);
        destination.put((byte) 0x7F);

        sequence.getBytes(7, destination);

        assertThat(destination.array()).containsExactly(0x7F, 0x08, 0xF9, 0xFA);
        assertThat(destination.hasRemaining()).isFalse();
    }

    @Test
    void getBytesCopiesIntoTheGivenRangeOfAByteArray() {
        byte[] destination = new byte[5];

        sequence.getBytes(2, destination, 1, 3);

        assertThat(destination).containsExactly(0x00, 0x03, 0x04, 0x05, 0x00);
    }

    @Test
    void getBytesOutsideTheSequenceOrTheDestinationIsOutOfBoundsAndLeavesTheDestinationUntouched() {
        ByteBuffer buffer = ByteBuffer.allocate(3);
        byte[] array = new byte[3];

        assertOutOfBounds(() -> sequence.getBytes(-1, buffer));
        assertOutOfBounds(() -> sequence.getBytes(8, buffer));
        assertOutOfBounds(() -> sequence.getBytes(-1, array, 0, 1));
        assertOutOfBounds(() -> sequence.getBytes(8, array, 0, 3));
        assertOutOfBounds(() -> sequence.getBytes(0, array, 2, 2));
        assertOutOfBounds(() -> sequence.getBytes(0, array, 0, -1));

        assertThat(buffer.position()).isZero();
        assertThat(buffer.array()).containsOnly(0);
        assertThat(array).containsOnly(0);
    }

    @Test
    void openInputStreamAtReturnsExactlyTheSubRange() throws IOException {
        try (InputStream stream = sequence.openInputStreamAt(3, 4)) {
            assertThat(stream.readAllBytes()).containsExactly(0x04, 0x05, 0x06, 0x07);
        }
    }

    @Test
    void openInputStreamAtReadsSingleBytesAsUnsignedValuesUntilTheEndOfTheRange() throws IOException {
        try (InputStream stream = sequence.openInputStreamAt(8, 2)) {
            assertThat(stream.read()).isEqualTo(0xF9);
            assertThat(stream.read()).isEqualTo(0xFA);
            assertThat(stream.read()).isEqualTo(-1);
        }
    }

    @Test
    void openInputStreamAtReadsInChunksNoLargerThanTheRemainingRange() throws IOException {
        byte[] destination = new byte[6];

        try (InputStream stream = sequence.openInputStreamAt(1, 5)) {
            assertThat(stream.available()).isEqualTo(5);
            assertThat(stream.read(destination, 1, 3)).isEqualTo(3);
            assertThat(stream.available()).isEqualTo(2);
            assertThat(stream.read(destination, 4, 0)).isZero();
            assertThat(stream.read(destination, 4, 2)).isEqualTo(2);
            assertThat(stream.read(destination, 0, 1)).isEqualTo(-1);
        }

        assertThat(destination).containsExactly(0x00, 0x02, 0x03, 0x04, 0x05, 0x06);
    }

    @Test
    void openInputStreamAtReadsNoMoreThanRemainsAndStaysAtItsEnd() throws IOException {
        byte[] destination = new byte[6];

        try (InputStream stream = sequence.openInputStreamAt(1, 5)) {
            assertOutOfBounds(() -> stream.read(new byte[2], 1, 2));
            assertThat(stream.read(destination, 0, 6)).isEqualTo(5);
            assertThat(stream.available()).isZero();
            assertThat(stream.read(destination, 0, 0)).isZero();
            assertThat(stream.read(destination, 0, 1)).isEqualTo(-1);
        }

        assertThat(destination).containsExactly(0x02, 0x03, 0x04, 0x05, 0x06, 0x00);
    }

    @Test
    void openInputStreamAtTheEndWithZeroLengthIsEmpty() throws IOException {
        try (InputStream stream = sequence.openInputStreamAt(10, 0)) {
            assertThat(stream.readAllBytes()).isEmpty();
        }
    }

    @Test
    void openInputStreamAtOutsideTheSequenceIsOutOfBounds() {
        assertOutOfBounds(() -> sequence.openInputStreamAt(-1, 1));
        assertOutOfBounds(() -> sequence.openInputStreamAt(10, 1));
        assertOutOfBounds(() -> sequence.openInputStreamAt(8, 3));
        assertOutOfBounds(() -> sequence.openInputStreamAt(3, -1));
        assertOutOfBounds(() -> sequence.openInputStreamAt(8, Integer.MAX_VALUE));
    }

    private static void assertOutOfBounds(ThrowingCallable read) {
        assertThatThrownBy(read).isInstanceOf(IndexOutOfBoundsException.class);
    }
}
