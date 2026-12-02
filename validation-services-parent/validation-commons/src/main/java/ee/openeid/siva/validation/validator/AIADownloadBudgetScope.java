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

import java.util.function.Supplier;

/**
 * Makes the AIA sources created during one validation share one {@link ValidationDownloadBudget}.
 * <p>
 * digidoc4j creates an AIA source for every signature of a container, through a factory that gets
 * no information about the container. Without a scope every source gets its own budget, so the
 * limits of AIA downloads would apply to a signature, not to the validation of the container.
 * <p>
 * The scope is bound to the thread that opens it. digidoc4j may create the AIA sources of the
 * signatures on the threads of its executor; SiVa gives it an executor that runs the tasks in the
 * thread that submits them. A thread can have one scope at a time.
 */
public final class AIADownloadBudgetScope implements AutoCloseable {

    private static final ThreadLocal<AIADownloadBudgetScope> CURRENT = new ThreadLocal<>();

    private ValidationDownloadBudget downloadBudget;

    private AIADownloadBudgetScope() {
    }

    /**
     * @throws IllegalStateException if the current thread already has a scope
     */
    public static AIADownloadBudgetScope open() {
        if (CURRENT.get() != null) {
            throw new IllegalStateException("The thread already has an AIA download budget scope");
        }
        AIADownloadBudgetScope scope = new AIADownloadBudgetScope();
        CURRENT.set(scope);
        return scope;
    }

    @Override
    public void close() {
        CURRENT.remove();
    }

    /**
     * Returns the download budget of the scope of the current thread, creating it on the first
     * call, or a new download budget if the thread has no scope.
     */
    public static ValidationDownloadBudget downloadBudget(Supplier<ValidationDownloadBudget> newDownloadBudget) {
        AIADownloadBudgetScope scope = CURRENT.get();
        return scope == null ? newDownloadBudget.get() : scope.getOrCreate(newDownloadBudget);
    }

    private ValidationDownloadBudget getOrCreate(Supplier<ValidationDownloadBudget> newDownloadBudget) {
        if (downloadBudget == null) {
            downloadBudget = newDownloadBudget.get();
        }
        return downloadBudget;
    }
}
