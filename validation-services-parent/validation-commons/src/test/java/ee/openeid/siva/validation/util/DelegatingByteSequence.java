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

public final class DelegatingByteSequence implements ByteSequence {

    public enum Failure {
        NONE, ON_OPEN, ON_READ
    }

    private final ByteSequence delegate;
    private final Failure failure;

    public DelegatingByteSequence(byte[] bytes, Failure failure) {
        this.delegate = new ArrayByteSequence(bytes);
        this.failure = failure;
    }

    @Override
    public int length() {
        return delegate.length();
    }

    @Override
    public byte byteAt(int index) {
        return delegate.byteAt(index);
    }

    @Override
    public InputStream openInputStreamAt(int index, int length) throws IOException {
        return switch (failure) {
            case NONE -> delegate.openInputStreamAt(index, length);
            case ON_OPEN -> throw new IOException("byte source failed");
            case ON_READ -> new InputStream() {
                @Override
                public int read() throws IOException {
                    throw new IOException("stream of the byte source failed");
                }
            };
        };
    }
}
