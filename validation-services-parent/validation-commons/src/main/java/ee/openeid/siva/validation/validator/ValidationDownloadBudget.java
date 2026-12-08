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

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * State of the downloads of one kind of external resource during one validation.
 * <p>
 * Each URL is downloaded at most once: the result, a failure included, is remembered and returned
 * again for the same URL. A failed download can take the whole time budget of a request, and DSS
 * asks again for every signature or certificate that refers to the same URL. A failure is returned
 * again as a {@link DownloadRejectedException} with the message of the failure.
 * <p>
 * At most {@code maxRequests} downloads are made. Further URLs fail without a request; the URLs
 * come from the validated document, so their number is not limited otherwise.
 * <p>
 * The downloads may take at most {@code maxDuration} in total. Once it is used up, further
 * URLs fail without a request; {@link TimeBoundedDataLoader} ends a request when the remaining
 * time runs out. Only the time spent downloading counts, not the rest of the validation.
 * <p>
 * Create a new instance for every validation, so that the results live for one validation only.
 * <p>
 * Not thread-safe: SiVa uses an instance only in the thread that runs the validation; the signatures
 * of a BDOC container are also validated in that thread.
 */
@Slf4j
public class ValidationDownloadBudget {

    private final int maxRequests;
    private final Duration maxDuration;
    private long downloadNanos;
    // One result for every download made, so its size is also the number of downloads
    private final Map<String, Result> results = new HashMap<>();

    public ValidationDownloadBudget(int maxRequests, Duration maxDuration) {
        this.maxRequests = maxRequests;
        this.maxDuration = maxDuration;
    }

    byte[] download(String url, Supplier<byte[]> download) {
        Result result = results.get(url);
        if (result != null) {
            log.debug("Returning the earlier result for {}", url);
            return result.getAgain();
        }
        if (results.size() >= maxRequests) {
            // Not remembered: the number of such URLs is not limited.
            // DSS callers log the failure themselves, with this message as the reason
            throw new DownloadRejectedException("The limit of " + maxRequests + " requests per validation has been reached");
        }
        if (remainingDuration().isZero()) {
            throw new DownloadRejectedException(
                    "The limit of " + maxDuration.toMillis() + " ms of download time per validation has been reached");
        }
        long start = System.nanoTime();
        result = Result.of(download);
        downloadNanos += System.nanoTime() - start;
        results.put(url, result);
        return result.get();
    }

    Duration getMaxDuration() {
        return maxDuration;
    }

    /** Time left for downloads, zero if used up. A download in progress counts only after it has ended. */
    Duration remainingDuration() {
        return Duration.ofNanos(Math.max(0, maxDuration.toNanos() - downloadNanos));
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

        // Not the earlier failure itself: DSS logs the failure of a signature policy document URL with its
        // stack trace, once for every signature that refers to the URL
        byte[] getAgain() {
            if (failure != null) {
                throw new DownloadRejectedException("The download failed earlier in this validation: " + failure.getMessage());
            }
            return content;
        }
    }
}
