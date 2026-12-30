(function (root, factory) {
  var api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  root.CastledEditorState = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict";

  /** Record a user edit against the file currently displayed by CodeMirror. */
  function recordChange(openFiles, modifiedPaths, path, content, origin) {
    // CodeMirror emits `setValue` while switching documents. That is display
    // synchronization, not a user edit, and must never create a phantom save.
    if (!path || !openFiles[path] || origin === "setValue") return false;
    openFiles[path].dirty = true;
    openFiles[path].content = content;
    modifiedPaths.add(path);
    return true;
  }

  function hasExternalChange(baseline, disk) {
    return baseline === null ? disk.exists : !disk.exists || disk.content !== baseline;
  }

  /** Number of leading characters to remove for one relative outdent step. */
  function outdentWidth(line, indentUnit) {
    if (!line) return 0;
    if (line.charAt(0) === "\t") return 1;
    var spaces = 0;
    var limit = Math.max(1, indentUnit || 2);
    while (spaces < limit && line.charAt(spaces) === " ") spaces++;
    return spaces;
  }

  function escapeRegExp(text) {
    return text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  }

  /**
   * Whitespace-tolerant equivalent of a literal find query.
   *
   * Long messages are routinely stored as folded YAML scalars, where a single
   * logical space is written as a line break plus the indentation of the next
   * line. Text copied out of such a message - from a preview that folded it
   * back into spaces, or from any renderer that reflows it - carries spaces
   * where the file has a newline, so a literal search finds nothing. Here every
   * run of whitespace in the query also matches a line break and the
   * indentation following it.
   *
   * The leading run is capped because this pattern is only ever used as a
   * fallback: an uncapped run is retried from every position of a long run of
   * spaces in the document, which costs time quadratic in that run's length.
   * Returns null for a query without whitespace, where the literal search is
   * already as tolerant as this one.
   */
  function buildLooseFindPattern(query, caseSensitive) {
    if (!query || !/\s/.test(query)) return null;
    var source = escapeRegExp(query)
      .replace(/[^\S\r\n]+/g, "[^\\S\\r\\n]{0,255}(?:\\r?\\n[^\\S\\r\\n]*)*[^\\S\\r\\n]");
    return new RegExp(source, caseSensitive ? "gm" : "gim");
  }

  return {
    recordChange: recordChange,
    hasExternalChange: hasExternalChange,
    outdentWidth: outdentWidth,
    buildLooseFindPattern: buildLooseFindPattern
  };
});
