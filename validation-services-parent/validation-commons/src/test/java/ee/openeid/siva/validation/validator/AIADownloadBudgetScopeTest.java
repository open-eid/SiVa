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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AIADownloadBudgetScopeTest {

    private static final Supplier<ValidationDownloadBudget> NEW_DOWNLOAD_BUDGET =
            () -> new ValidationDownloadBudget(1, Duration.ofSeconds(1));

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @AfterEach
    void shutdownExecutor() {
        executor.shutdownNow();
    }

    @Test
    void downloadBudget_WhenThreadHasNoScope_ReturnsNewDownloadBudgetEachTime() {
        assertThat(AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET),
                not(sameInstance(AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET))));
    }

    @Test
    void downloadBudget_WhenThreadHasScope_ReturnsSameDownloadBudgetEachTime() {
        try (AIADownloadBudgetScope scope = AIADownloadBudgetScope.open()) {
            assertThat(AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET),
                    sameInstance(AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET)));
        }
    }

    @Test
    void downloadBudget_WhenScopeIsOpenedAgain_ReturnsAnotherDownloadBudget() {
        ValidationDownloadBudget earlier;
        try (AIADownloadBudgetScope scope = AIADownloadBudgetScope.open()) {
            earlier = AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET);
        }

        try (AIADownloadBudgetScope scope = AIADownloadBudgetScope.open()) {
            assertThat(AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET), not(sameInstance(earlier)));
        }
    }

    @Test
    void downloadBudget_WhenScopeHasBeenClosed_ReturnsNewDownloadBudget() {
        ValidationDownloadBudget inScope;
        try (AIADownloadBudgetScope scope = AIADownloadBudgetScope.open()) {
            inScope = AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET);
        }

        assertThat(AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET), not(sameInstance(inScope)));
    }

    @Test
    void open_WhenThreadAlreadyHasScope_ThrowsAndKeepsThatScope() {
        try (AIADownloadBudgetScope scope = AIADownloadBudgetScope.open()) {
            ValidationDownloadBudget inScope = AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET);

            assertThrows(IllegalStateException.class, AIADownloadBudgetScope::open);

            assertThat(AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET), sameInstance(inScope));
        }
    }

    @Test
    void downloadBudget_WhenRequestedOnAnotherThread_ReturnsNewDownloadBudgetThere() throws Exception {
        try (AIADownloadBudgetScope scope = AIADownloadBudgetScope.open()) {
            ValidationDownloadBudget inScope = AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET);

            assertThat(downloadBudgetOnExecutorThread(), not(sameInstance(inScope)));
        }
    }

    private ValidationDownloadBudget downloadBudgetOnExecutorThread() throws Exception {
        return executor.submit(() -> AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET)).get(10, TimeUnit.SECONDS);
    }
}
