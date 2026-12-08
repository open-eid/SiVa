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

/**
 * Failure of a URL that is rejected without a request: its protocol is not accepted, a limit of
 * downloads per validation has been reached, or its download failed earlier in the validation.
 * <p>
 * Has no stack trace: DSS logs the failure of a signature policy document URL with its stack trace,
 * and the number of rejected URLs, and of signatures that refer to a URL, is not limited, as they come
 * from the validated document.
 */
class DownloadRejectedException extends DSSExternalResourceException {

    DownloadRejectedException(String message) {
        super(message);
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
