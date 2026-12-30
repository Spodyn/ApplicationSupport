package com.unifiedsupportinbox.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.URI;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SafeProviderFileDownloaderTests {

    @Test
    void rejectsDnsRebindingStylePrivateResolution() throws Exception {
        SafeProviderFileDownloader downloader = downloader("127.0.0.1");

        assertThatThrownBy(() -> downloader.validateForDownload(SafeProviderFileDownloader.Provider.SLACK,
                URI.create("https://files.slack.com/files-pri/T1/F1/report.pdf")))
                .isInstanceOf(UnsafeProviderDownloadException.class)
                .hasMessageContaining("non-public");
    }

    @Test
    void rejectsPrivateIpv4AndIpv6Ranges() throws Exception {
        for (String address : new String[] {"10.0.0.1", "100.64.0.1", "169.254.169.254", "192.168.1.1", "fc00::1", "fe80::1", "::1"}) {
            SafeProviderFileDownloader downloader = downloader(address);
            assertThatThrownBy(() -> downloader.validateForDownload(SafeProviderFileDownloader.Provider.TEAMS,
                    URI.create("https://graph.microsoft.com/v1.0/me/drive/items/1/content")))
                    .isInstanceOf(UnsafeProviderDownloadException.class);
        }
    }

    @Test
    void rejectsRedirectDestinationThatIsNotAnAllowedPublicProviderHost() throws Exception {
        SafeProviderFileDownloader downloader = downloader("8.8.8.8");

        assertThatThrownBy(() -> downloader.validateForDownload(SafeProviderFileDownloader.Provider.SLACK,
                URI.create("https://169.254.169.254/latest/meta-data")))
                .isInstanceOf(UnsafeProviderDownloadException.class)
                .hasMessageContaining("allowlisted");
    }

    @Test
    void allowsAnHttpsProviderDownloadResolvedToPublicAddress() throws Exception {
        SafeProviderFileDownloader downloader = downloader("8.8.8.8");

        assertThat(downloader.validateForDownload(SafeProviderFileDownloader.Provider.TELEGRAM,
                URI.create("https://api.telegram.org/file/bot-token/file_1")))
                .isEqualTo(URI.create("https://api.telegram.org/file/bot-token/file_1"));
    }

    @Test
    void enforcesMaximumResponseSizeBeforeReturningBytes() {
        byte[] oversized = new byte[25 * 1024 * 1024 + 1];

        assertThatThrownBy(() -> SafeProviderFileDownloader.readBounded(new ByteArrayInputStream(oversized), System.nanoTime() + 60_000_000_000L))
                .isInstanceOf(UnsafeProviderDownloadException.class)
                .hasMessageContaining("25 MiB");
    }

    @Test
    void connectsOnlyToAnAddressCheckedAtConnectionTime() {
        AtomicInteger lookups = new AtomicInteger();
        SafeProviderFileDownloader downloader = new SafeProviderFileDownloader(host -> new InetAddress[] {
                InetAddress.getByName(lookups.incrementAndGet() == 1 ? "8.8.8.8" : "127.0.0.1")});

        assertThatThrownBy(() -> downloader.download(SafeProviderFileDownloader.Provider.SLACK,
                URI.create("https://files.slack.com/files-pri/T1/F1/report.pdf"), new byte[] {'t'}))
                .isInstanceOf(UnsafeProviderDownloadException.class)
                .hasMessageContaining("non-public");
        assertThat(lookups).hasValue(2);
    }

    @Test
    void stopsASenderThatNeverFinishes() {
        java.io.InputStream endless = new java.io.InputStream() {
            @Override public int read() { return 'a'; }
            @Override public int read(byte[] buffer, int offset, int length) {
                java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
                buffer[offset] = 'a';
                return 1;
            }
        };

        assertThatThrownBy(() -> SafeProviderFileDownloader.readBounded(endless, System.nanoTime() + 100_000_000L))
                .isInstanceOf(UnsafeProviderDownloadException.class)
                .hasMessageContaining("too long");
    }

    private static SafeProviderFileDownloader downloader(String answer) throws Exception {
        InetAddress resolved = InetAddress.getByName(answer);
        return new SafeProviderFileDownloader(ignored -> new InetAddress[] {resolved});
    }
}
