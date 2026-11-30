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

class ArrayByteSequenceTest {

    private static final byte[] BYTES = {0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, (byte) 0xF9, (byte) 0xFA};

    private final ByteSequence sequence = new ArrayByteSequence(BYTES);

    @Test
    void sequenceCannotBeCreatedWithoutAnArray() {
        assertThatThrownBy(() -> new ArrayByteSequence(null)).isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void lengthIsTheNumberOfBytes() {
        assertThat(sequence.length()).isEqualTo(10);
        assertThat(new ArrayByteSequence(new byte[0]).length()).isZero();
    }

    @Test
    void byteAtReturnsTheByteAtTheIndex() {
        assertThat(sequence.byteAt(0)).isEqualTo((byte) 0x01);
        assertThat(sequence.byteAt(9)).isEqualTo((byte) 0xFA);
    }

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
    void openInputStreamAtReturnsExactlyTheSubRange() throws IOException {
        try (InputStream stream = sequence.openInputStreamAt(3, 4)) {
            assertThat(stream.readAllBytes()).containsExactly(0x04, 0x05, 0x06, 0x07);
        }
    }

    @Test
    void openInputStreamAtTheEndWithZeroLengthIsEmpty() throws IOException {
        try (InputStream stream = sequence.openInputStreamAt(10, 0)) {
            assertThat(stream.readAllBytes()).isEmpty();
        }
    }

    @Test
    void negativeIndexIsOutOfBounds() {
        assertOutOfBounds(() -> sequence.byteAt(-1));
        assertOutOfBounds(() -> sequence.getBytes(-1, ByteBuffer.allocate(1)));
        assertOutOfBounds(() -> sequence.getBytes(-1, new byte[1], 0, 1));
        assertOutOfBounds(() -> sequence.openInputStreamAt(-1, 1));
    }

    @Test
    void indexAtLengthIsOutOfBounds() {
        assertOutOfBounds(() -> sequence.byteAt(10));
        assertOutOfBounds(() -> sequence.getBytes(10, ByteBuffer.allocate(1)));
        assertOutOfBounds(() -> sequence.getBytes(10, new byte[1], 0, 1));
        assertOutOfBounds(() -> sequence.openInputStreamAt(10, 1));
    }

    @Test
    void rangeCrossingTheEndIsOutOfBounds() {
        assertOutOfBounds(() -> sequence.getBytes(8, ByteBuffer.allocate(3)));
        assertOutOfBounds(() -> sequence.getBytes(8, new byte[3], 0, 3));
        assertOutOfBounds(() -> sequence.openInputStreamAt(8, 3));
    }

    @Test
    void negativeOrOverflowingLengthIsOutOfBounds() {
        assertOutOfBounds(() -> sequence.getBytes(0, new byte[1], 0, -1));
        assertOutOfBounds(() -> sequence.openInputStreamAt(3, -1));
        assertOutOfBounds(() -> sequence.openInputStreamAt(8, Integer.MAX_VALUE));
    }

    @Test
    void destinationRangeOutsideTheDestinationArrayIsOutOfBounds() {
        assertOutOfBounds(() -> sequence.getBytes(0, new byte[2], 1, 2));
    }

    private static void assertOutOfBounds(ThrowingCallable read) {
        assertThatThrownBy(read).isInstanceOf(IndexOutOfBoundsException.class);
    }
}
