package codes.castled.servermanager.watch;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.net.ssl.HttpsURLConnection;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** GitHub public metadata only. Never follow a URL from a response or read a credential. */
final class GitHub {
    private static final int MAX_BODY = 2 * 1024 * 1024;

    interface Fetch {
        Response get(String path, String etag) throws IOException;
    }

    record Response(int code, String etag, String body) {
        JsonElement json() throws IOException {
            if (code != 200) throw new IOException("GitHub HTTP " + code);
            return JsonParser.parseString(body);
        }
    }

    static final class RateLimited extends IOException {
        final long until;

        RateLimited(long until) {
            super("GitHub rate limit");
            this.until = until;
        }
    }

    private record Head(String sha, String tag, String etag) {}
    private final Fetch fetch;

    GitHub(Fetch fetch) {
        this.fetch = fetch;
    }

    Comparison check(Watch watch, Comparison previous) throws IOException {
        try {
            Head upstream = head(watch.source(), previous == null ? null : new Head(previous.head(), previous.tag(), previous.etag()));
            Head fork = watch.fork() == null ? new Head(watch.incorporated(), "", "")
                    : head(watch.fork(), previous == null ? null : new Head(previous.base(), "", previous.forkEtag()));
            String base = fork.sha();
            if (base.isEmpty() || base.equals(upstream.sha())) {
                return new Comparison(base, upstream.sha(), 0, 0, base.isEmpty() ? "unknown base, review required" : "",
                        List.of(), 0, List.of(), false, upstream.tag(), upstream.etag(), fork.etag());
            }
            if (previous != null && previous.head().equals(upstream.sha()) && previous.base().equals(base)
                    && previous.problem().isEmpty() && previous.tag().equals(upstream.tag())) return previous;
            // Pin both sides even if a branch moves during the request. A snapshot's local commit
            // never goes into this URL: that SHA belongs to an unrelated repository.
            Response response = get(watch.source(), "/compare/" + base + "..." + upstream.sha() + "?per_page=1", "");
            if (response.code() == 404 || response.code() == 422) {
                return new Comparison(base, upstream.sha(), 0, 0, "unknown base or unrelated histories, review required",
                        List.of(), 0, List.of(), false, upstream.tag(), upstream.etag(), fork.etag());
            }
            JsonObject data = response.json().getAsJsonObject();
            int ahead = data.get("ahead_by").getAsInt();
            int behind = data.get("behind_by").getAsInt();
            if (ahead < 0 || behind < 0 || (ahead == 0 && behind == 0)) throw new IOException("Invalid GitHub comparison");
            String problem = "";
            if (behind > 0 && watch.fork() == null) problem = "upstream history changed, review required";
            else if (behind > 0 && ahead > 0) problem = "diverged, review required";
            List<String> files = new ArrayList<>();
            Set<String> paths = new LinkedHashSet<>();
            for (JsonElement item : data.getAsJsonArray("files")) {
                JsonObject file = item.getAsJsonObject();
                String name = file.get("filename").getAsString();
                files.add(name.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}§]", "?"));
                paths.add(name);
                if (file.has("previous_filename")) paths.add(file.get("previous_filename").getAsString());
            }
            // GitHub lists at most 300 files. At the cap we cannot prove a version file stayed untouched.
            boolean unchanged = !watch.versionFile().isEmpty() && behind == 0 && files.size() < 300
                    && !paths.contains(watch.versionFile());
            List<String> overlaps = watch.patches().stream().filter(paths::contains).toList();
            return new Comparison(base, upstream.sha(), ahead, watch.fork() == null ? 0 : behind, problem,
                    files.stream().limit(6).map(f -> f.substring(0, Math.min(120, f.length()))).toList(),
                    files.size(), overlaps, unchanged, upstream.tag(), upstream.etag(), fork.etag());
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid GitHub response", invalid);
        }
    }

    private Head head(Watch.Source source, Head previous) throws IOException {
        String tag = "";
        String etag = previous == null ? "" : previous.etag();
        Response result;
        if (source.kind().equals("release")) {
            result = get(source, "/releases/latest", etag);
            if (result.code() == 304 && previous != null) return previous;
            tag = result.json().getAsJsonObject().get("tag_name").getAsString();
            if (tag.isBlank() || tag.length() > 180 || tag.matches("(?s).*[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}§].*")) {
                throw new IOException("Invalid release tag");
            }
            etag = result.etag();
            result = get(source, "/commits?sha=" + encode("refs/tags/" + tag) + "&per_page=1", "");
        } else {
            String ref = source.kind().equals("branch") ? "refs/heads/" : "refs/tags/";
            result = get(source, "/commits?sha=" + encode(ref + source.ref()) + "&per_page=1", etag);
            if (result.code() == 304 && previous != null) return previous;
            etag = result.etag();
        }
        String sha = result.json().getAsJsonArray().get(0).getAsJsonObject().get("sha").getAsString();
        if (!sha.matches(Watch.SHA)) throw new IOException("Invalid commit identifier");
        return new Head(sha, tag, etag);
    }

    private Response get(Watch.Source source, String query, String etag) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Check cancelled");
        return fetch.get("/repos/" + source.repo() + query, etag);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static Response request(String path, String etag) throws IOException {
        HttpsURLConnection request = (HttpsURLConnection) URI.create("https://api.github.com" + path).toURL().openConnection();
        request.setRequestMethod("GET");
        request.setInstanceFollowRedirects(false);
        request.setUseCaches(false);
        request.setConnectTimeout(5_000);
        request.setReadTimeout(10_000);
        request.setRequestProperty("User-Agent", "Allium-ServerManager");
        request.setRequestProperty("Accept", "application/vnd.github+json");
        if (etag != null && !etag.isBlank()) request.setRequestProperty("If-None-Match", etag);
        try {
            int code = request.getResponseCode();
            if (code == 403 || code == 429) {
                long now = System.currentTimeMillis();
                long retry = now + 1000L * Math.max(60, request.getHeaderFieldInt("Retry-After", 60));
                if ("0".equals(request.getHeaderField("X-RateLimit-Remaining"))) {
                    retry = Math.max(retry, TimeUnit.SECONDS.toMillis(request.getHeaderFieldLong("X-RateLimit-Reset", 0)));
                }
                throw new RateLimited(retry);
            }
            if (code != 200) return new Response(code, "", "");
            try (InputStream stream = request.getInputStream()) {
                byte[] bytes = stream.readNBytes(MAX_BODY + 1);
                if (bytes.length > MAX_BODY) throw new IOException("GitHub response exceeded 2 MiB");
                return new Response(code, request.getHeaderField("ETag"), new String(bytes, StandardCharsets.UTF_8));
            }
        } finally {
            request.disconnect();
        }
    }
}
