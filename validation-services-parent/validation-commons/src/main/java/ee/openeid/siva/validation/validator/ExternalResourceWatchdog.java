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

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Schedules the download duration budget checks of {@link TimeBoundedDataLoader}.
 * <p>
 * Deliberately not an {@link java.util.concurrent.Executor}: an {@code Executor} bean in the
 * application context disables Spring Boot's auto-configured {@code applicationTaskExecutor}.
 */
public class ExternalResourceWatchdog implements AutoCloseable {

    private static final String THREAD_NAME = "siva-ext-resource-watchdog";

    private final ScheduledThreadPoolExecutor executor;

    public ExternalResourceWatchdog() {
        this(createExecutor());
    }

    ExternalResourceWatchdog(ScheduledThreadPoolExecutor executor) {
        this.executor = executor;
    }

    public ScheduledFuture<?> schedule(Runnable task, Duration delay) {
        return executor.schedule(task, delay.toNanos(), TimeUnit.NANOSECONDS);
    }

    /**
     * Stops accepting new tasks. Tasks already scheduled still run at their delay, so downloads
     * in flight keep their budget.
     */
    @Override
    public void close() {
        executor.shutdown();
    }

    static ScheduledThreadPoolExecutor createExecutor() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME);
            thread.setDaemon(true);
            return thread;
        });
        // Without this, a cancelled task stays in the queue until its delay ends, so every
        // completed download would keep its task (and request) referenced for the full budget.
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
}
