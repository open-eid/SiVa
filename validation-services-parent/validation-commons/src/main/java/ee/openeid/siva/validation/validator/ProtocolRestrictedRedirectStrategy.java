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

import eu.europa.esig.dss.spi.client.http.Protocol;
import org.apache.hc.client5.http.impl.DefaultRedirectStrategy;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.protocol.HttpContext;

import java.util.List;

/**
 * Follows a redirect only if the target protocol is one of the accepted protocols.
 */
public class ProtocolRestrictedRedirectStrategy extends DefaultRedirectStrategy {

    private final List<Protocol> acceptedProtocols;

    public ProtocolRestrictedRedirectStrategy(List<Protocol> acceptedProtocols) {
        this.acceptedProtocols = List.copyOf(acceptedProtocols);
    }

    @Override
    public boolean isRedirectAllowed(HttpHost currentTarget, HttpHost newTarget, HttpRequest redirect, HttpContext context) {
        return TimeBoundedDataLoader.isAcceptedScheme(acceptedProtocols, newTarget.getSchemeName())
                && super.isRedirectAllowed(currentTarget, newTarget, redirect, context);
    }
}
