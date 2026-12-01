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

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.nio.charset.StandardCharsets;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class StrictZipTestArchives {

    public static final String REFUSAL_PREFIX = "ZIP container refused: ";
    public static final String LISTED_ENTRY_NAME = "made-up-listed-entry.txt";
    public static final String HIDDEN_ENTRY_NAME = "made-up-hidden-entry.txt";

    public static byte[] hiddenEntryArchive() {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored(LISTED_ENTRY_NAME, ascii("listed content"));
        zip.stored(HIDDEN_ENTRY_NAME, ascii("hidden content")).omitFromCentralDirectory();
        return zip.build();
    }

    public static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

}
