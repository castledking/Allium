package codes.castled.servermanager.watch;

import java.util.List;

/** The base and head are always GitHub commits in the same repository network. */
record Comparison(String base, String head, int incoming, int local, String problem, List<String> files,
                  int fileCount, List<String> overlaps, boolean versionUnchanged, String tag, String etag, String forkEtag) {

    boolean pending() {
        return incoming > 0 || !problem.isEmpty();
    }

    String link(Watch watch) {
        String repo = "https://github.com/" + watch.source().repo();
        return base.isEmpty() || base.equals(head) ? repo + "/commit/" + head : repo + "/compare/" + base + "..." + head;
    }

    String notice(Watch watch) {
        // Keep URLs (including diff links), remote names and commit text out of the shared alert feed.
        String suffix = " · /sm watch status " + watch.id();
        String line = summary(watch, false);
        int available = 300 - suffix.length();
        if (line.length() <= available) return line + suffix;
        int end = Character.isHighSurrogate(line.charAt(available - 2)) ? available - 2 : available - 1;
        return line.substring(0, end) + "…" + suffix;
    }

    String summary(Watch watch) {
        return summary(watch, true);
    }

    private String summary(Watch watch, boolean details) {
        StringBuilder line = new StringBuilder(watch.name());
        if (details && !tag.isEmpty()) line.append(" · ").append(tag);
        if (incoming > 0) line.append(" · ").append(incoming).append(incoming == 1 ? " upstream commit" : " upstream commits");
        if (local > 0) line.append(" · ").append(local).append(local == 1 ? " local commit" : " local commits");
        if (!problem.isEmpty()) line.append(" · ").append(problem);
        if (!pending()) line.append(" · up to date");
        if (watch.dirty()) line.append(" · dirty snapshot");
        if (versionUnchanged && !watch.version().isEmpty()) line.append(" · ").append(watch.version()).append(" unchanged");
        if (pending() && !watch.review().isEmpty()) {
            List<String> names = watch.review();
            int last = names.size() - 1;
            line.append(" · review ");
            if (last > 0) line.append(String.join(", ", names.subList(0, last))).append(" and ");
            line.append(names.get(last));
        }
        return line.toString();
    }
}
