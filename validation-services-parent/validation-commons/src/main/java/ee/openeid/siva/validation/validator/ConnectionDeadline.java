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

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.AbstractList;
import java.util.List;

/**
 * Refuses to connect to an address or to start a TLS handshake once the deadline of the request
 * running on the current thread has passed.
 * <p>
 * {@code HttpUriRequest.abort()} only closes the socket bound at that moment. Without this check
 * HttpClient would go on to the next address of the host, each with its own connect timeout, and
 * a TLS handshake there would run without any budget.
 * <p>
 * Uses only HttpClient's public extension points, {@link DnsResolver} and {@link TlsSocketStrategy}.
 * {@code DnsResolver} gets no {@code HttpContext}, so the deadline is kept per thread: the classic
 * HttpClient connects on the thread that executes the request.
 */
final class ConnectionDeadline {

    private static final ThreadLocal<Long> DEADLINE_NANOS = new ThreadLocal<>();

    private ConnectionDeadline() {
    }

    static void set(long deadlineNanos) {
        DEADLINE_NANOS.set(deadlineNanos);
    }

    static void clear() {
        DEADLINE_NANOS.remove();
    }

    /**
     * HttpClient tries the resolved addresses in turn and takes each one from the list just before
     * connecting to it, so the deadline is checked before every connection attempt.
     */
    static DnsResolver dnsResolver(DnsResolver delegate) {
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                return delegate.resolve(host);
            }

            @Override
            public List<InetSocketAddress> resolve(String host, int port) throws UnknownHostException {
                List<InetSocketAddress> addresses = delegate.resolve(host, port);
                return new AbstractList<>() {
                    @Override
                    public InetSocketAddress get(int index) {
                        check();
                        return addresses.get(index);
                    }

                    @Override
                    public int size() {
                        return addresses.size();
                    }
                };
            }

            @Override
            public String resolveCanonicalHostname(String host) throws UnknownHostException {
                return delegate.resolveCanonicalHostname(host);
            }
        };
    }

    static TlsSocketStrategy tlsSocketStrategy(TlsSocketStrategy delegate) {
        return (socket, target, port, attachment, context) -> {
            check();
            return delegate.upgrade(socket, target, port, attachment, context);
        };
    }

    private static void check() {
        Long deadlineNanos = DEADLINE_NANOS.get();
        if (deadlineNanos != null && System.nanoTime() - deadlineNanos >= 0) {
            // Unchecked: an IOException would only move HttpClient on to the next address
            throw new IllegalStateException("Max download duration exceeded");
        }
    }
}
