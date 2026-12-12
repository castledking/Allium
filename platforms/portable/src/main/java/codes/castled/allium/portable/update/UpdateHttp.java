package codes.castled.allium.portable.update;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * The updater's HTTP: HTTPS only (plain HTTP is allowed to the loopback address, for tests), redirects
 * followed by hand so each hop is checked, size caps on everything read, and no cookies or
 * credentials. Plain {@link HttpURLConnection}, so it runs on Java 8.
 */
public class UpdateHttp {

    /** A text response; {@code body} is null when the server answered 304 Not Modified. */
    public static final class Text {
        public final int status;
        public final String body;
        public final String etag;

        public Text(int status, String body, String etag) {
            this.status = status;
            this.body = body;
            this.etag = etag;
        }
    }

    /** Receives download progress, in bytes. */
    public interface Progress {
        void update(long done, long total);
    }

    private static final int MAX_REDIRECTS = 5;

    private final String userAgent;
    private final boolean githubOnly;

    public UpdateHttp(String userAgent) {
        this(userAgent, false);
    }

    public UpdateHttp(String userAgent, boolean githubOnly) {
        this.userAgent = userAgent;
        this.githubOnly = githubOnly;
    }

    /** GETs text, sending {@code If-None-Match} when an ETag is known. */
    public Text getText(String url, String etag, int maxBytes) throws IOException {
        HttpURLConnection connection = open(url, "application/vnd.github+json", etag);
        try {
            int status = connection.getResponseCode();
            if (status == 304) return new Text(304, null, etag);
            if (status < 200 || status >= 300) throw new IOException("HTTP " + status + " from " + host(url));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(connection.getInputStream(), out, maxBytes, -1, null);
            return new Text(status, new String(out.toByteArray(), StandardCharsets.UTF_8), connection.getHeaderField("ETag"));
        } finally {
            connection.disconnect();
        }
    }

    /** Downloads a file to {@code target}, which is overwritten. */
    public void download(String url, File target, long maxBytes, Progress progress) throws IOException {
        HttpURLConnection connection = open(url, "application/octet-stream", null);
        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new IOException("HTTP " + status + " from " + host(url));
            long total = connection.getContentLengthLong();
            if (total > maxBytes) throw new IOException("the file is larger than " + (maxBytes / (1024 * 1024)) + " MiB");
            OutputStream out = new FileOutputStream(target);
            try {
                long written = copy(connection.getInputStream(), out, maxBytes, total, progress);
                if (written == 0) throw new IOException("the download was empty");
            } finally {
                out.close();
            }
        } finally {
            connection.disconnect();
        }
    }

    /** Opens a connection, following up to five redirects and checking every URL on the way. */
    protected HttpURLConnection open(String url, String accept, String etag) throws IOException {
        String current = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URL checked = checkedUrl(current, githubOnly);
            HttpURLConnection connection = (HttpURLConnection) checked.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(60000);
            connection.setRequestProperty("User-Agent", userAgent);
            connection.setRequestProperty("Accept", accept);
            if (etag != null && !etag.isEmpty()) connection.setRequestProperty("If-None-Match", etag);
            int status = connection.getResponseCode();
            if (status >= 300 && status < 400 && status != 304) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null) throw new IOException("a redirect from " + host(current) + " had no location");
                try {
                    current = new URI(current).resolve(location).toString();
                } catch (URISyntaxException | IllegalArgumentException bad) {
                    throw new IOException("a redirect from " + host(current) + " was malformed");
                }
                continue;
            }
            return connection;
        }
        throw new IOException("too many redirects from " + host(url));
    }

    /** HTTPS, or HTTP to the loopback address only. */
    static URL checkedUrl(String url) throws IOException {
        return checkedUrl(url, false);
    }

    static URL checkedUrl(String url, boolean githubOnly) throws IOException {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException bad) {
            throw new IOException("not a valid URL: " + url);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        String host = uri.getHost();
        if (host == null || host.isEmpty()) throw new IOException("the URL has no host: " + url);
        host = host.toLowerCase(java.util.Locale.ROOT);
        boolean loopback = host.equals("127.0.0.1") || host.equals("localhost") || host.equals("[::1]") || host.equals("::1");
        if (!scheme.equals("https") && !(scheme.equals("http") && loopback)) {
            throw new IOException("updates are only fetched over HTTPS (got " + url + ")");
        }
        if (githubOnly && !loopback && !host.equals("api.github.com") && !host.equals("github.com")
                && !host.equals("release-assets.githubusercontent.com") && !host.equals("objects.githubusercontent.com")
                && !host.equals("github-releases.githubusercontent.com")) {
            throw new IOException("the native updater does not fetch releases from " + host);
        }
        return uri.toURL();
    }

    static String host(String url) {
        try {
            String host = new URI(url).getHost();
            return host == null ? url : host;
        } catch (URISyntaxException bad) {
            return url;
        }
    }

    private static long copy(InputStream in, OutputStream out, long maxBytes, long total, Progress progress) throws IOException {
        try {
            byte[] buffer = new byte[16384];
            long done = 0;
            long reported = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                done += read;
                if (done > maxBytes) throw new IOException("the response is larger than " + (maxBytes / 1024) + " KiB");
                out.write(buffer, 0, read);
                if (progress != null && done - reported >= 256 * 1024) {
                    reported = done;
                    progress.update(done, total);
                }
            }
            if (progress != null) progress.update(done, total);
            return done;
        } finally {
            in.close();
        }
    }
}
