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

import eu.europa.esig.dss.service.http.commons.CommonsDataLoader;
import eu.europa.esig.dss.spi.client.http.NativeHTTPDataLoader;
import eu.europa.esig.dss.spi.client.http.Protocol;
import eu.europa.esig.dss.spi.exception.DSSExternalResourceException;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequest;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.io.HttpClientConnectionManager;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

/**
 * HTTP(S) data loader that enforces an absolute time budget per request, covering connecting,
 * the TLS handshake, response headers, body and redirects. The budget of a request is
 * {@code maxDownloadDuration}, or what is left of the total time of the {@link ValidationDownloadBudget}
 * if that is less.
 * <p>
 * {@code readTimeout} alone does not bound a request: it only limits the wait between two reads
 * and resets on every byte received.
 * <p>
 * Not bounded by the budget: FILE, FTP and LDAP URLs (handled outside HttpClient, if accepted).
 * <p>
 * URLs with an accepted protocol are downloaded through the given {@link ValidationDownloadBudget}.
 */
@Slf4j
public class TimeBoundedDataLoader extends CommonsDataLoader {

    private static final int MAX_REDIRECTS = 5;
    private static final List<Protocol> HTTP_AND_HTTPS = List.of(Protocol.HTTP, Protocol.HTTPS);

    private final ExternalResourceWatchdog watchdog;
    private final Duration maxDownloadDuration;
    private final int maxResponseSize;
    private final List<Protocol> acceptedProtocols;
    private final ValidationDownloadBudget downloadBudget;
    /**
     * Selects how accepted URLs other than HTTP(S) are loaded. By default DSS loads them
     * ({@link #fileGet(String)}, {@link #ftpGet(String)}, {@link #ldapGet(String)}: no timeouts,
     * no size limit). When enabled, they are loaded with JDK URLConnection under the connect and
     * socket timeouts and the maximum response size, like a {@link NativeHTTPDataLoader} does;
     * LDAP URLs then fail, as the JDK has no handler for them.
     */
    @Setter
    private boolean nonHttpUrlsLoadedWithUrlConnection;

    public TimeBoundedDataLoader(ExternalResourceWatchdog watchdog, Duration maxDownloadDuration, int maxResponseSize,
                                 List<Protocol> acceptedProtocols, ValidationDownloadBudget downloadBudget) {
        this.watchdog = watchdog;
        this.maxDownloadDuration = maxDownloadDuration;
        this.maxResponseSize = maxResponseSize;
        this.acceptedProtocols = List.copyOf(acceptedProtocols);
        this.downloadBudget = downloadBudget;
        setHttpClientResponseHandler(new MaxSizeHttpClientResponseHandler(maxResponseSize));
        // HttpClient's default retry strategy retries 429/503 and sleeps for the server-supplied
        // Retry-After. abort() does not interrupt that sleep, so a retry would outlast the budget.
        setRetryStrategy(new DefaultHttpRequestRetryStrategy(0, TimeValue.ZERO_MILLISECONDS));
    }

    @Override
    public byte[] get(String url) {
        // CommonsDataLoader.get() also dispatches file:, ftp: and ldap: URLs, and sends any
        // unknown scheme to httpGet()
        String scheme = schemeOf(url);
        if (!isAcceptedScheme(acceptedProtocols, scheme)) {
            throw new DSSExternalResourceException("The requested url protocol is not supported: " + url);
        }
        return downloadBudget.download(url, () -> download(url, scheme));
    }

    private byte[] download(String url, String scheme) {
        if (nonHttpUrlsLoadedWithUrlConnection && !isAcceptedScheme(HTTP_AND_HTTPS, scheme)) {
            NativeHTTPDataLoader urlConnectionLoader = new NativeHTTPDataLoader();
            urlConnectionLoader.setConnectTimeout(getTimeoutConnection());
            urlConnectionLoader.setReadTimeout(getTimeoutSocket());
            urlConnectionLoader.setMaxInputSize(maxResponseSize);
            return urlConnectionLoader.get(url);
        }
        return super.get(url);
    }

    @Override
    protected byte[] execute(CloseableHttpClient client, HttpUriRequest request) throws IOException {
        // Same steps as CommonsDataLoader.execute(), with one deadline shared by the watchdog and
        // ConnectionDeadline
        Duration budget = maxDownloadDuration;
        String limit = "Max download duration of " + maxDownloadDuration.toMillis() + " ms exceeded";
        Duration remaining = downloadBudget.remainingDuration();
        if (remaining.compareTo(budget) < 0) {
            budget = remaining;
            limit = "Max download duration per validation of " + downloadBudget.getMaxDuration().toMillis() + " ms exceeded";
        }
        long deadlineNanos = System.nanoTime() + budget.toNanos();
        HttpHost httpHost = getHttpHost(request);
        HttpContext context = getHttpContext(httpHost);
        ScheduledFuture<?> abortTask = watchdog.schedule(request::abort, Duration.ofNanos(deadlineNanos - System.nanoTime()));
        ConnectionDeadline.set(deadlineNanos);
        try {
            return client.execute(httpHost, request, context, getHttpClientResponseHandler());
        } catch (IOException | RuntimeException e) {
            if (System.nanoTime() - deadlineNanos < 0) {
                throw e;
            }
            // DSS callers log the failure themselves, with this message as the reason
            log.debug("{}: {}", limit, request.getRequestUri());
            throw new IOException(limit, e);
        } finally {
            abortTask.cancel(false);
            ConnectionDeadline.clear();
        }
    }

    @Override
    protected HttpClientConnectionManager getConnectionManager() {
        // Same settings as CommonsDataLoader.getConnectionManager() in DSS 6.2.d4j.1, only the TLS
        // strategy and DNS resolver are wrapped in ConnectionDeadline. Compare with that method
        // when upgrading DSS.
        PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setTlsSocketStrategy(ConnectionDeadline.tlsSocketStrategy(getTlsSocketStrategy()))
                .setDefaultSocketConfig(getSocketConfig())
                .setMaxConnTotal(getConnectionsMaxTotal())
                .setMaxConnPerRoute(getConnectionsMaxPerRoute())
                .setDnsResolver(ConnectionDeadline.dnsResolver(getDnsResolver()))
                .build();
        connectionManager.setDefaultConnectionConfig(ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(getTimeoutConnection()))
                .setTimeToLive(TimeValue.ofMilliseconds(getConnectionTimeToLive()))
                .build());
        return connectionManager;
    }

    /** Replaced in tests: the JDK has no way to make a host name resolve to chosen addresses. */
    DnsResolver getDnsResolver() {
        return SystemDefaultDnsResolver.INSTANCE;
    }

    @Override
    protected HttpClientBuilder getHttpClientBuilder(String url) {
        return super.getHttpClientBuilder(url).setRedirectStrategy(new ProtocolRestrictedRedirectStrategy(acceptedProtocols));
    }

    @Override
    protected RequestConfig.Builder getRequestConfigBuilder() {
        return super.getRequestConfigBuilder().setMaxRedirects(MAX_REDIRECTS);
    }

    /**
     * Exact, case-insensitive scheme match. {@link Protocol#isTheSame(String)} is a prefix match,
     * so {@code HTTP} would also accept {@code https:} URLs.
     */
    static boolean isAcceptedScheme(List<Protocol> acceptedProtocols, String scheme) {
        return scheme != null && acceptedProtocols.stream().anyMatch(protocol -> protocol.getName().equalsIgnoreCase(scheme));
    }

    private static String schemeOf(String url) {
        int colon = url == null ? -1 : url.indexOf(':');
        return colon > 0 ? url.substring(0, colon) : null;
    }
}
