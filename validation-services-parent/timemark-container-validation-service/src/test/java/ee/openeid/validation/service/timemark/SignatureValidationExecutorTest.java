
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

package ee.openeid.validation.service.timemark;

import ee.openeid.siva.validation.validator.AIADownloadBudgetScope;
import ee.openeid.siva.validation.validator.ValidationDownloadBudget;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SignatureValidationExecutorTest {

    private static final Supplier<ValidationDownloadBudget> NEW_DOWNLOAD_BUDGET =
            () -> new ValidationDownloadBudget(1, Duration.ofSeconds(1));

    private final SignatureValidationExecutor executor = new SignatureValidationExecutor();

    @Test
    void submit_DoesNotRunTaskBeforeGet() {
        AtomicInteger runs = new AtomicInteger();

        Future<Integer> future = executor.submit(runs::incrementAndGet);

        assertThat(runs.get(), is(0));
    }

    @Test
    void get_RunsTaskOnCallingThread() throws Exception {
        Future<Thread> future = executor.submit(Thread::currentThread);

        assertThat(future.get(), sameInstance(Thread.currentThread()));
    }

    @Test
    void get_WhenCalledAgain_ReturnsSameResultWithoutRunningTaskAgain() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        Future<Integer> future = executor.submit(runs::incrementAndGet);

        assertThat(future.get(), is(1));
        assertThat(future.get(), is(1));
        assertThat(runs.get(), is(1));
    }

    @Test
    void get_WhenCallingThreadHasDownloadBudgetScope_RunsTaskInThatScope() throws Exception {
        try (AIADownloadBudgetScope scope = AIADownloadBudgetScope.open()) {
            ValidationDownloadBudget inScope = AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET);

            assertThat(executor.submit(() -> AIADownloadBudgetScope.downloadBudget(NEW_DOWNLOAD_BUDGET)).get(),
                    sameInstance(inScope));
        }
    }

    @Test
    void get_WhenTaskThrows_ThrowsExecutionExceptionWithCause() {
        IllegalStateException failure = new IllegalStateException("failure");
        Future<Object> future = executor.submit(() -> {
            throw failure;
        });

        ExecutionException exception = assertThrows(ExecutionException.class, future::get);
        assertThat(exception.getCause(), sameInstance(failure));
    }

    @Test
    void execute_ThrowsUnsupportedOperationException() {
        assertThrows(UnsupportedOperationException.class, () -> executor.execute(() -> {}));
    }

    @Test
    void submitRunnable_ThrowsUnsupportedOperationException() {
        assertThrows(UnsupportedOperationException.class, () -> executor.submit(() -> {}));
    }

    @Test
    void cancel_ThrowsUnsupportedOperationException() {
        Future<Integer> future = executor.submit(() -> 1);

        assertThrows(UnsupportedOperationException.class, () -> future.cancel(false));
    }

    @Test
    void getWithTimeout_ThrowsUnsupportedOperationException() {
        Future<Integer> future = executor.submit(() -> 1);

        assertThrows(UnsupportedOperationException.class, () -> future.get(1, TimeUnit.SECONDS));
    }

    @Test
    void isDone_ThrowsUnsupportedOperationException() {
        Future<Integer> future = executor.submit(() -> 1);

        assertThrows(UnsupportedOperationException.class, future::isDone);
    }

    @Test
    void isCancelled_ThrowsUnsupportedOperationException() {
        Future<Integer> future = executor.submit(() -> 1);

        assertThrows(UnsupportedOperationException.class, future::isCancelled);
    }
}
