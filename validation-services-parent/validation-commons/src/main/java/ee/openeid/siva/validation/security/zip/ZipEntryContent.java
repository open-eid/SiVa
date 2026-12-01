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
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ZipEntryContent {

    public static byte[] read(ByteSequence archive, ZipStructure.Entry entry) throws IOException {
        try (InputStream data = openData(archive, entry)) {
            return entry.deflated() ? inflate(data, entry) : readDeclaredSize(data, entry);
        }
    }

    private static InputStream openData(ByteSequence archive, ZipStructure.Entry entry) throws IOException {
        try {
            return archive.openInputStreamAt(entry.fileDataOffset(), entry.fileDataEnd() - entry.fileDataOffset());
        } catch (IndexOutOfBoundsException e) {
            throw new IOException("entry data is outside the archive", e);
        }
    }

    private static byte[] inflate(InputStream data, ZipStructure.Entry entry) throws IOException {
        Inflater inflater = new Inflater(true);
        try {
            return readDeclaredSize(new InflaterInputStream(data, inflater), entry);
        } finally {
            inflater.end();
        }
    }

    private static byte[] readDeclaredSize(InputStream content, ZipStructure.Entry entry) throws IOException {
        int declaredSize = declaredSize(entry);
        byte[] bytes = content.readNBytes(declaredSize);
        if (bytes.length < declaredSize) {
            throw new EOFException("entry data is shorter than its declared size");
        }
        return bytes;
    }

    private static int declaredSize(ZipStructure.Entry entry) throws IOException {
        try {
            return Math.toIntExact(entry.uncompressedSize());
        } catch (ArithmeticException e) {
            throw new IOException("declared entry size is too large", e);
        }
    }

}
