package codes.castled.allium.portable.update;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** One published Allium release, as GitHub's releases API describes it. */
public final class Release {

    /** A file attached to the release. */
    public static final class Asset {
        public final String name;
        public final String url;
        public final long size;

        public Asset(String name, String url, long size) {
            this.name = name;
            this.url = url;
            this.size = size;
        }
    }

    public final String tag;
    public final ReleaseVersion version;
    public final String title;
    public final String body;
    public final boolean prerelease;
    public final String pageUrl;
    public final String publishedAt;
    public final List<Asset> assets;

    public Release(String tag, ReleaseVersion version, String title, String body, boolean prerelease,
                   String pageUrl, String publishedAt, List<Asset> assets) {
        this.tag = tag;
        this.version = version;
        this.title = title == null ? "" : title;
        this.body = body == null ? "" : body;
        this.prerelease = prerelease;
        this.pageUrl = pageUrl == null ? "" : pageUrl;
        this.publishedAt = publishedAt == null ? "" : publishedAt;
        this.assets = Collections.unmodifiableList(new ArrayList<Asset>(assets));
    }

    public Asset asset(String name) {
        for (Asset asset : assets) if (asset.name.equals(name)) return asset;
        return null;
    }

    /** The date part of {@link #publishedAt}, such as {@code 2026-12-05}. */
    public String date() {
        return publishedAt.length() >= 10 ? publishedAt.substring(0, 10) : publishedAt;
    }

    /**
     * Reads a GitHub releases API response (a JSON array). Drafts, entries without a version tag and
     * malformed entries are skipped.
     */
    public static List<Release> parseFeed(String json) {
        List<Object> items = MiniJson.array(MiniJson.parse(json));
        if (items == null) throw new IllegalArgumentException("The release feed is not a list.");
        List<Release> out = new ArrayList<Release>();
        for (Object item : items) {
            Map<String, Object> release = MiniJson.object(item);
            if (release == null || MiniJson.bool(release, "draft")) continue;
            String tag = MiniJson.string(release, "tag_name");
            ReleaseVersion version = ReleaseVersion.parse(tag);
            if (version == null) continue;
            List<Asset> assets = new ArrayList<Asset>();
            List<Object> rawAssets = MiniJson.array(release.get("assets"));
            if (rawAssets != null) {
                for (Object rawAsset : rawAssets) {
                    Map<String, Object> asset = MiniJson.object(rawAsset);
                    String name = MiniJson.string(asset, "name");
                    String url = MiniJson.string(asset, "browser_download_url");
                    if (name != null && url != null) assets.add(new Asset(name, url, MiniJson.number(asset, "size", -1)));
                }
            }
            out.add(new Release(tag, version, MiniJson.string(release, "name"), MiniJson.string(release, "body"),
                    MiniJson.bool(release, "prerelease") || version.isPrerelease(), MiniJson.string(release, "html_url"),
                    MiniJson.string(release, "published_at"), assets));
        }
        return out;
    }
}
