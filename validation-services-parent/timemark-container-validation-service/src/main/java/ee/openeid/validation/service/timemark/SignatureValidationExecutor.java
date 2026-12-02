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

import java.util.Collection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Executor on which digidoc4j validates the signatures of a container. Runs no threads: a task given
 * to {@link #submit(Callable)} runs when its result is first requested, in the thread that requests
 * it.
 * <p>
 * The default executor of digidoc4j is a thread pool shared by all validations: a container whose
 * AIA downloads stall would keep its threads, and the signatures of other validations would wait.
 * In the thread of the request, the AIA sources that digidoc4j creates for the signatures also share
 * the {@link ee.openeid.siva.validation.validator.AIADownloadBudgetScope} of the validation.
 * <p>
 * digidoc4j submits the signatures of a container and then requests their results one by one in the
 * same thread, so the signatures are validated one after another in the thread of the request, and
 * the signatures after the first one that fails are not validated.
 * <p>
 * digidoc4j only calls {@link #submit(Callable)} and {@link Future#get()}; all other operations are
 * unsupported. Cannot be shut down: it holds no threads, and SiVa uses it for the lifetime of the
 * application.
 */
public class SignatureValidationExecutor implements ExecutorService {

    @Override
    public <T> Future<T> submit(Callable<T> task) {
        return new DeferredFuture<>(task);
    }

    @Override
    public <T> Future<T> submit(Runnable task, T result) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Future<?> submit(Runnable task) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> List<Future<T>> invokeAll(Collection<? extends Callable<T>> tasks) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> List<Future<T>> invokeAll(Collection<? extends Callable<T>> tasks, long timeout, TimeUnit unit) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> T invokeAny(Collection<? extends Callable<T>> tasks) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> T invokeAny(Collection<? extends Callable<T>> tasks, long timeout, TimeUnit unit) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void execute(Runnable command) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void shutdown() {
        throw new UnsupportedOperationException();
    }

    @Override
    public List<Runnable> shutdownNow() {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isShutdown() {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isTerminated() {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) {
        throw new UnsupportedOperationException();
    }

    private static final class DeferredFuture<T> implements Future<T> {

        private final FutureTask<T> task;

        private DeferredFuture(Callable<T> callable) {
            task = new FutureTask<>(callable);
        }

        @Override
        public T get() throws InterruptedException, ExecutionException {
            // FutureTask runs the task once, so a later get() returns the same result
            task.run();
            return task.get();
        }

        @Override
        public T get(long timeout, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isDone() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isCancelled() {
            throw new UnsupportedOperationException();
        }
    }
}
