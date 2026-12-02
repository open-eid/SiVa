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

package ee.openeid.siva.validation.validator;

import lombok.extern.slf4j.Slf4j;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * State of the downloads of one kind of external resource during one validation.
 * <p>
 * Each URL is downloaded at most once: the result, a failure included, is remembered and returned
 * again for the same URL. A failed download can take the whole time budget of a request, and DSS
 * asks again for every signature or certificate that refers to the same URL.
 * <p>
 * Create a new instance for every validation, so that the results live for one validation only.
 */
@Slf4j
public class ValidationDownloadBudget {

    private final Map<String, Result> results = new HashMap<>();

    byte[] download(String url, Supplier<byte[]> download) {
        Result result = results.get(url);
        if (result == null) {
            result = Result.of(download);
            results.put(url, result);
        } else {
            log.debug("Returning the earlier result for {}", url);
        }
        return result.get();
    }

    private record Result(byte[] content, RuntimeException failure) {

        static Result of(Supplier<byte[]> download) {
            try {
                return new Result(download.get(), null);
            } catch (RuntimeException e) {
                return new Result(null, e);
            }
        }

        byte[] get() {
            if (failure != null) {
                throw failure;
            }
            return content;
        }
    }
}
