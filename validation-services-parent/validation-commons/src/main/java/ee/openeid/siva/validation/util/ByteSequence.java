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

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Objects;

public interface ByteSequence {

    int length();

    byte byteAt(int index);

    default void getBytes(int index, ByteBuffer dst) {
        final int dstLength = dst.remaining();

        Objects.checkFromIndexSize(index, dstLength, length());

        for (int i = 0; i < dstLength; ++i) {
            dst.put(byteAt(index + i));
        }
    }

    default void getBytes(int index, byte[] dst, int dstOffset, int dstLength) {
        Objects.checkFromIndexSize(index, dstLength, length());
        Objects.checkFromIndexSize(dstOffset, dstLength, dst.length);

        for (int i = 0; i < dstLength; ++i) {
            dst[dstOffset + i] = byteAt(index + i);
        }
    }

    default InputStream openInputStreamAt(int index, int length) throws IOException {
        Objects.checkFromIndexSize(index, length, length());
        final int end = index + length;

        return new InputStream() {

            private int position = index;

            @Override
            public int read() {
                return (position < end)
                        ? byteAt(position++) & 0xff
                        : -1;
            }

            @Override
            public int read(byte[] dst, int dstOffset, int dstLength) {
                Objects.checkFromIndexSize(dstOffset, dstLength, dst.length);

                if (dstLength == 0) {
                    return 0;
                }
                if (position >= end) {
                    return -1;
                }

                final int count = Math.min(dstLength, end - position);

                getBytes(position, dst, dstOffset, count);
                position += count;

                return count;
            }

            @Override
            public int available() {
                return end - position;
            }

        };
    }

}
