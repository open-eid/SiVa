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

import eu.europa.esig.dss.spi.exception.DSSExternalResourceException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Supplier;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.emptyArray;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ValidationDownloadBudgetTest {

    private static final byte[] CONTENT = "content".getBytes(StandardCharsets.US_ASCII);
    private static final Duration LONG_DURATION = Duration.ofHours(1);

    @Test
    void download_WhenSameUrlFailedBefore_FailsWithEarlierMessageWithoutStackTrace() {
        ValidationDownloadBudget downloadBudget = new ValidationDownloadBudget(1, LONG_DURATION);
        DSSExternalResourceException failure = new DSSExternalResourceException("failed");
        Supplier<byte[]> download = () -> {
            throw failure;
        };
        assertThat(assertThrows(DSSExternalResourceException.class, () -> downloadBudget.download("url", download)),
                sameInstance(failure));

        // DSS logs the failure of a signature policy document URL with its stack trace, once for every signature
        // that refers to the URL
        for (int i = 0; i < 3; i++) {
            assertIsEarlierFailure(assertThrows(DSSExternalResourceException.class,
                    () -> downloadBudget.download("url", download)), "failed");
        }
    }

    @Test
    void download_WhenLimitIsReached_FailsWithoutStackTrace() {
        ValidationDownloadBudget requestsUsedUp = new ValidationDownloadBudget(1, LONG_DURATION);
        requestsUsedUp.download("url-1", () -> CONTENT);
        ValidationDownloadBudget durationUsedUp = new ValidationDownloadBudget(Integer.MAX_VALUE, Duration.ofMillis(1));
        durationUsedUp.download("url-1", () -> {
            sleep(Duration.ofMillis(5));
            return CONTENT;
        });

        // DSS logs the failure of every skipped URL with its stack trace, and the number of URLs is not limited
        assertThat(assertThrows(DSSExternalResourceException.class,
                () -> requestsUsedUp.download("url-2", () -> CONTENT)).getStackTrace(), emptyArray());
        assertThat(assertThrows(DSSExternalResourceException.class,
                () -> durationUsedUp.download("url-2", () -> CONTENT)).getStackTrace(), emptyArray());
    }

    private static void assertIsEarlierFailure(Throwable failure, String earlierMessage) {
        assertThat(failure, instanceOf(DSSExternalResourceException.class));
        assertThat(failure.getMessage(), is("The download failed earlier in this validation: " + earlierMessage));
        assertThat(failure.getStackTrace(), emptyArray());
        assertThat(failure.getCause(), nullValue());
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
