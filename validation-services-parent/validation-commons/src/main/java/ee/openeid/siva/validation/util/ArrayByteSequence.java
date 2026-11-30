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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Objects;

public class ArrayByteSequence implements ByteSequence {

    private final byte[] bytes;

    public ArrayByteSequence(byte[] bytes) {
        this.bytes = Objects.requireNonNull(bytes);
    }

    @Override
    public int length() {
        return bytes.length;
    }

    @Override
    public byte byteAt(int index) {
        return bytes[index];
    }

    @Override
    public void getBytes(int index, ByteBuffer dst) {
        Objects.checkFromIndexSize(index, dst.remaining(), length());
        dst.put(bytes, index, dst.remaining());
    }

    @Override
    public void getBytes(int index, byte[] dst, int dstOffset, int dstLength) {
        Objects.checkFromIndexSize(index, dstLength, length());
        Objects.checkFromIndexSize(dstOffset, dstLength, dst.length);
        System.arraycopy(bytes, index, dst, dstOffset, dstLength);
    }

    @Override
    public InputStream openInputStreamAt(int index, int length) {
        Objects.checkFromIndexSize(index, length, length());
        return new ByteArrayInputStream(bytes, index, length);
    }

}
