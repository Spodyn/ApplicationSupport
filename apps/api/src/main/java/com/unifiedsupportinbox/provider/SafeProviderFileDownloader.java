package com.unifiedsupportinbox.provider;

import com.unifiedsupportinbox.OutboundAddressPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.util.Timeout;

/**
 * Downloads provider-owned file URLs without ever accepting arbitrary network destinations.
 *
 * <p>Callers must obtain the URL from the provider's authenticated file API using a provider
 * file identifier.  The URL is then checked again for every redirect and every resolved address
 * must be globally routable before a request is made.</p>
 */
public final class SafeProviderFileDownloader {

    private static final int MAX_REDIRECTS = 3;
    private static final int MAX_BYTES = 25 * 1024 * 1024;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration DOWNLOAD_LIMIT = Duration.ofSeconds(60);
    private static final Map<Provider, List<String>> ALLOWED_HOSTS = allowedHosts();

    private final CloseableHttpClient client;
    private final AddressResolver resolver;

    public SafeProviderFileDownloader() {
        this(InetAddress::getAllByName);
    }

    SafeProviderFileDownloader(AddressResolver resolver) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        // The client connects to exactly the addresses this resolver returns, so a name that changes its
        // answer between the check and the connection gains nothing. TLS still verifies the host name.
        DnsResolver checked = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                InetAddress[] addresses = resolver.resolve(host);
                OutboundAddressPolicy.requirePublic(host, addresses);
                return addresses;
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
        this.client = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(checked)
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(Timeout.of(CONNECT_TIMEOUT))
                                .setSocketTimeout(Timeout.of(REQUEST_TIMEOUT)).build())
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(Timeout.of(REQUEST_TIMEOUT)).build())
                .disableRedirectHandling().disableCookieManagement().disableAutomaticRetries().disableAuthCaching()
                .build();
    }

    public DownloadedFile download(Provider provider, URI providerFileUrl, byte[] bearerToken) {
        if (bearerToken == null || bearerToken.length == 0) {
            throw new IllegalArgumentException("Provider authorization token is required.");
        }
        URI current = validateForDownload(provider, providerFileUrl);
        byte[] authorization = null;
        try {
            authorization = new byte["Bearer ".length() + bearerToken.length];
            System.arraycopy("Bearer ".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, authorization, 0, "Bearer ".length());
            System.arraycopy(bearerToken, 0, authorization, "Bearer ".length(), bearerToken.length);

            long deadline = System.nanoTime() + DOWNLOAD_LIMIT.toNanos();
            for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
                HttpGet request = new HttpGet(current);
                request.setHeader("Authorization", new String(authorization, java.nio.charset.StandardCharsets.US_ASCII));
                try (ClassicHttpResponse response = client.executeOpen(null, request, null)) {
                    if (isRedirect(response.getCode())) {
                        if (redirects == MAX_REDIRECTS) throw new UnsafeProviderDownloadException("Too many provider redirects.");
                        Header location = response.getFirstHeader("Location");
                        if (location == null) throw new UnsafeProviderDownloadException("Provider redirect has no location.");
                        current = validateForDownload(provider, current.resolve(location.getValue()));
                        // Drop the redirect's body unread: a hostile one could be endless.
                        request.cancel();
                        continue;
                    }
                    if (response.getCode() < 200 || response.getCode() >= 300) {
                        request.cancel();
                        throw new UnsafeProviderDownloadException("Provider download returned HTTP " + response.getCode() + ".");
                    }
                    Header type = response.getFirstHeader("Content-Type");
                    try {
                        byte[] bytes = response.getEntity() == null ? new byte[0] : readBounded(response.getEntity().getContent(), deadline);
                        return new DownloadedFile(bytes, type == null ? null : type.getValue());
                    } catch (IOException | RuntimeException exception) {
                        request.cancel();
                        throw exception;
                    }
                } catch (UnknownHostException exception) {
                    throw new UnsafeProviderDownloadException("Provider file URL resolves to a non-public address or is unknown.", exception);
                } catch (IOException exception) {
                    throw new UnsafeProviderDownloadException("Provider download failed.", exception);
                }
            }
            throw new UnsafeProviderDownloadException("Too many provider redirects.");
        } finally {
            if (authorization != null) Arrays.fill(authorization, (byte) 0);
        }
    }

    URI validateForDownload(Provider provider, URI uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new UnsafeProviderDownloadException("Provider file URL must be an absolute HTTPS URL without user info or fragment.");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (ALLOWED_HOSTS.get(provider).stream().noneMatch(allowed -> host.equals(allowed) || host.endsWith("." + allowed))) {
            throw new UnsafeProviderDownloadException("Provider file URL host is not allowlisted.");
        }
        try {
            OutboundAddressPolicy.requirePublic(host, resolver.resolve(host));
        } catch (UnknownHostException exception) {
            throw new UnsafeProviderDownloadException("Provider file URL resolves to a non-public address or is unknown.", exception);
        }
        return uri.normalize();
    }

    static byte[] readBounded(InputStream input, long deadline) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        for (int read; (read = input.read(buffer)) != -1;) {
            if (bytes.size() + read > MAX_BYTES) throw new UnsafeProviderDownloadException("Provider file exceeds the 25 MiB limit.");
            // Every read has its own timeout; this stops a sender that keeps the connection alive byte by byte.
            if (System.nanoTime() - deadline > 0) throw new UnsafeProviderDownloadException("Provider download took too long.");
            bytes.write(buffer, 0, read);
        }
        return bytes.toByteArray();
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static Map<Provider, List<String>> allowedHosts() {
        Map<Provider, List<String>> hosts = new EnumMap<>(Provider.class);
        hosts.put(Provider.SLACK, List.of("slack.com"));
        hosts.put(Provider.TEAMS, List.of("graph.microsoft.com"));
        hosts.put(Provider.TELEGRAM, List.of("api.telegram.org"));
        return Map.copyOf(hosts);
    }

    public enum Provider { SLACK, TEAMS, TELEGRAM }

    public record DownloadedFile(byte[] bytes, String contentType) {
        public DownloadedFile { bytes = bytes.clone(); }
    }

    @FunctionalInterface
    interface AddressResolver { InetAddress[] resolve(String host) throws UnknownHostException; }
}
