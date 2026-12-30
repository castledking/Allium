/** Allium ServerManager: same-origin editor and live console. */
(function () {
  "use strict";

  var sessionId;
  var consoleView = null;
  var consoleActive = false;
  var treeRequest = 0;
  var textRequest = 0;
  var trusted = false;
  var sessionEnded = false;
  var closingSession = false;
  var sessionStatusTimer = null;
  var sessionStatusPromise = null;
  var serverPendingCount = 0;
  var fileOperations = 0;
  var queueVersion = 0;

  var sessionBasePath = "";
  var sessionRootPath = "";
  var currentPath = "";
  var openFiles = Object.create(null);  // relPath -> { content, dirty }
  var modifiedPaths = new Set();
  var applyInProgress = false;
  var selectedPaths = new Set();  // relPaths selected via checkboxes in current dir
  var nodeEditorActive = false;
  var nodeSkriptPath = null;  // .sk path when in node mode (or "new-script.sk" for create new)
  var modalResolve = null;
  var modalPreviousFocus = null;

  var nodeGraph = { nodes: [], connections: [] };  // nodes: [{ id, type, content, x, y }], connections: [{ fromNode, toNode }]
  var nodeIdCounter = 0;
  var nodeDragState = null;
  var connectionDragState = null;  // { fromNode, fromOutput, pendingLine, endX, endY }
  var selectedNodeId = null;       // when set, sidebar shows INSPECTOR
  var connectorDisconnectMode = null;  // { nodeId, conn: "input"|"output" } when user clicked once to show X; click again to break
  var folderPathSet = Object.create(null);
  var folderIndexPaths = [];
  var folderIndexRequest = null;
  var folderIndexExpires = 0;
  var folderIndexIncomplete = false;
  var folderJumpMatches = [];
  var folderJumpSelectedIndex = -1;
  var findState = null;  // { query, caseSensitive, allMatches, currentIndex, markers, currentMarker, term } for the find/replace widget; term is the search term that produced the matches, a RegExp once the whitespace-tolerant pass took over
  var untitledCounter = 0;
  var textureEditor = null;
  var imageOpenToken = 0;

  var NODE_PRESETS = {
    trigger: ["on load:", "on join:", "on quit:", "on break:", "on place:", "on chat:", "every 1 second:", "command /<text>:"],
    condition: ["if block is grass:", "if player has permission \"\":", "if chance of 50%:", "else:"],
    effect: ["send \"\" to player", "broadcast \"\"", "cancel event", "wait 1 second", "stop"]
  };


  var el = function (id) { return document.getElementById(id); };
  var $ = function (sel, root) { return (root || document).querySelector(sel); };
  var $$ = function (sel, root) { return Array.from((root || document).querySelectorAll(sel)); };

  function parseUrl() {
    var match = window.location.pathname.match(/^\/editor\/([a-zA-Z0-9_-]+)\/?$/);
    sessionId = match && match[1];
    return !!sessionId;
  }

  // The ID selects a session, while an HttpOnly cookie authenticates it.
  function request(path, body, allowMissing) {
    if (sessionEnded || !sessionId) return Promise.reject(new Error("Session ended"));
    var options = {
      method: body === undefined ? "GET" : "POST",
      credentials: "same-origin",
      mode: "same-origin",
      redirect: "error",
      cache: "no-store",
      headers: { "X-ServerManager-Session": sessionId, "X-ServerManager": "1" }
    };
    if (body !== undefined) {
      // Gecko turns the document's no-referrer policy into Origin: null on
      // same-origin POSTs. Send just the origin, never the session path.
      options.referrerPolicy = "strict-origin";
      options.headers["Content-Type"] = "application/json";
      options.body = JSON.stringify(body);
    }
    return fetch(path, options).then(function (response) {
      if (allowMissing && response.status === 404) return response;
      return checkApiResponse(response);
    });
  }

  function apiGet(path) {
    return request(path);
  }

  function checkApiResponse(response) {
    if (response.status === 410 || response.status === 401) {
      return response.json().catch(function () { return {}; }).then(function (data) {
        showSessionEnded(!!data.closed);
        throw new Error(data.closed ? "Session closed" : "Session expired");
      });
    }
    if (!response.ok) {
      if (response.headers && (response.headers.get("content-type") || "").includes("application/json")) {
        return response.json().then(function (data) { throw new Error(data.error || data.message || response.status + " " + response.statusText); });
      }
      throw new Error(response.status + " " + response.statusText);
    }
    return response;
  }

  function apiPost(path, body) {
    return request(path, body).then(function (r) { return r.json(); });
  }

  function loadSession() {
    return apiGet("/api/editor/session").then(function (r) { return r.json(); }).then(function (data) {
      if (!data.valid) {
        if (data.closed || data.expired) showSessionEnded(!!data.closed);
        throw new Error(data.closed ? "Session closed" : "Invalid or expired session");
      }
      trusted = !!data.trusted;
      sessionBasePath = normalizeFolderPath(data.basePath);
      rememberFolderPath(sessionBasePath);
      sessionRootPath = (data.rootPath && String(data.rootPath).trim()) || "";
      serverPendingCount = data.pending || 0;
      applyBranding(data.branding);
      return data;
    });
  }

  function applyBranding(branding) {
    branding = branding || {};
    var name = typeof branding.name === "string" && branding.name.trim() ? branding.name.trim().slice(0, 100) : "ServerManager";
    var label = el("editor-server-name");
    var icon = el("editor-server-icon");
    if (label) label.textContent = name;
    if (icon) {
      var useIcon = typeof branding.icon === "string" && /^data:image\/png;base64,[a-zA-Z0-9+/=]+$/.test(branding.icon);
      icon.hidden = !useIcon;
      icon.onerror = function () { icon.hidden = true; };
      if (useIcon) icon.src = branding.icon;
    }
    document.title = (sessionEnded ? "Session closed" : "Editor") + " – " + name;
  }

  function showSessionEnded(closed) {
    sessionEnded = true;
    closingSession = false;
    if (sessionStatusTimer !== null) window.clearInterval(sessionStatusTimer);
    if (el("compare-dialog")?.open) el("compare-dialog").close();
    treeRequest++;
    textRequest++;
    if (consoleView) consoleView.dispose();
    if (el("panel-header")) el("panel-header").classList.add("hidden");
    if (el("editor-context-menu")) hideContextMenu();
    sessionStatusTimer = null;
    if (modalResolve) {
      var resolve = modalResolve;
      hideModal();
      resolve(false);
    }
    imageOpenToken++;
    if (textureEditor) textureEditor.close();
    modifiedPaths.clear();
    openFiles = Object.create(null);
    ["editor-workspace", "console-view", "editor-global-find"].forEach(function (id) {
      var block = el(id);
      if (block) block.classList.add("hidden");
    });
    var expired = el("editor-session");
    var ended = el("editor-session-closed");
    if (expired) expired.classList.toggle("hidden", closed);
    if (el("session-error")) el("session-error").textContent = "This session has expired.";
    if (ended) ended.classList.toggle("hidden", !closed);
    document.title = closed ? "Session closed – ServerManager" : "Session expired – ServerManager";

  }

  function checkSessionStatus() {
    if (sessionEnded || closingSession) return Promise.resolve();
    if (sessionStatusPromise) return sessionStatusPromise;
    var version = queueVersion;
    sessionStatusPromise = apiGet("/api/editor/session").then(function (r) { return r.json(); }).then(function (data) {
      if (data.closed || data.expired) { showSessionEnded(!!data.closed); return; }
      if (!data.valid) { showSessionEnded(false); return; }
      if (consoleView) consoleView.setCommands(data.consoleCommands === true);
      if (consoleView && !data.console) {
        setView(false);
        consoleView.dispose();
        consoleView = null;
        el("nav-console").classList.add("hidden");
      }
      // A poll started before a mutation cannot clear its close confirmation.
      if (version === queueVersion) {
        var hadPending = serverPendingCount > 0;
        serverPendingCount = data.pending || 0;
        if (hadPending && !serverPendingCount) {
          folderIndexExpires = 0;
          if (!consoleActive) renderFileTree(currentPath, el("file-tree-list"));
        }
      }
      trusted = !!data.trusted;
      el("editor-trust-banner")?.classList.toggle("hidden", trusted);
      updateApplyButton();
      applyBranding(data.branding);
    }).catch(function () {
      // Keep local edits while the server reconnects. Explicit revocation is handled above.
    }).finally(function () { sessionStatusPromise = null; });
    return sessionStatusPromise;
  }

  function pendingChanges() {
    var open = Object.keys(openFiles).filter(function (path) { return openFiles[path].pending; }).length;
    return Math.max(serverPendingCount, open);
  }

  function closeEditorSession() {
    if (sessionEnded || closingSession) return;
    if (applyInProgress || fileOperations || modalResolve) { showToast("Finish the current action before closing the session."); return; }
    var pending = pendingChanges();
    var confirmation = modifiedPaths.size || pending
      ? showModal("Close this session? " + modifiedPaths.size + " unsaved file(s) and " + pending + " queued change(s) will be discarded.", "Close session")
      : Promise.resolve(true);
    confirmation.then(function (ok) {
      if (!ok) return;
      closingSession = true;
      var button = el("editor-close-session");
      if (button) button.disabled = true;
      var close = apiPost("/api/editor/session/close", {});
      return close.then(function (data) {
        if (!data.success) throw new Error(data.error || "Could not close session");
        showSessionEnded(true);
      }).catch(function (error) {
        showToast("Could not close session: " + error.message);
      }).finally(function () {
        closingSession = false;
        if (button) button.disabled = false;
      });
    }).catch(function (error) { showToast(error.message); });
  }

  function shouldShowNodeToggle() {
    return nodeEditorActive || /(^|\/)skript(?:\/scripts(?:\/.*)?)?$/i.test(currentPath);
  }

  function updateNodeToggleVisibility() {
    var toggle = el("editor-node-toggle");
    if (!toggle) return;

    if (shouldShowNodeToggle()) {
      toggle.classList.remove("hidden");
      toggle.textContent = nodeEditorActive ? "File editor" : "Node editor";
      toggle.title = nodeEditorActive ? "Switch back to text file editor" : "Switch to node editor for Skript";
    } else {
      toggle.classList.add("hidden");
    }
  }

  function showModal(message, confirmLabel, options) {
    options = options || {};
    var modal = el("editor-modal");
    var msgEl = el("editor-modal-message");
    var confirmBtn = el("editor-modal-confirm");
    var inputEl = el("editor-modal-input");
    var locationEl = el("editor-modal-location");
    var filesEl = el("editor-modal-files");
    var sizeEl = el("editor-modal-size");
    if (!modal || !msgEl || !confirmBtn) return Promise.reject(new Error("Modal elements missing"));
    if (sizeEl) {
      sizeEl.classList.toggle("hidden", !options.pngSize);
      if (options.pngSize) setupSizePicker(sizeEl, options.pngSize);
    }
    msgEl.textContent = message;
    confirmBtn.textContent = confirmLabel || "OK";
    if (locationEl) locationEl.classList.add("hidden");
    if (filesEl) {
      filesEl.replaceChildren();
      (options.files || []).forEach(function (path) {
        var item = document.createElement("li");
        item.textContent = path;
        filesEl.appendChild(item);
      });
      filesEl.classList.toggle("hidden", !options.files || options.files.length === 0);
    }
    if (inputEl) {
      inputEl.oninput = null;
      if (options.showInput) {
        inputEl.classList.remove("hidden");
        inputEl.value = options.inputValue || "";
        inputEl.placeholder = options.inputPlaceholder || "";
        if (typeof options.onInput === "function") {
          var update = function () { options.onInput(inputEl.value); };
          inputEl.oninput = update;
          update();
        }
      } else {
        inputEl.classList.add("hidden");
        inputEl.value = "";
      }
    }
    modalPreviousFocus = document.activeElement;
    modal.classList.remove("hidden");
    (options.showInput && inputEl ? inputEl : confirmBtn).focus();
    return new Promise(function (resolve) {
      modalResolve = resolve;
    });
  }

  /** Size presets and custom width/height for "New PNG"; keeps `size` ({ width, height }) up to date. */
  function setupSizePicker(container, size) {
    var widthInput = el("editor-modal-width");
    var heightInput = el("editor-modal-height");
    var presets = $$("[data-size]", container);
    var sync = function () {
      presets.forEach(function (btn) {
        var n = parseInt(btn.dataset.size, 10);
        btn.setAttribute("aria-pressed", n === size.width && n === size.height ? "true" : "false");
      });
    };
    var read = function () {
      size.width = Math.max(1, Math.min(4096, parseInt(widthInput.value, 10) || 1));
      size.height = Math.max(1, Math.min(4096, parseInt(heightInput.value, 10) || 1));
      sync();
    };
    widthInput.value = String(size.width);
    heightInput.value = String(size.height);
    widthInput.oninput = read;
    heightInput.oninput = read;
    presets.forEach(function (btn) {
      btn.onclick = function () {
        var n = parseInt(btn.dataset.size, 10);
        widthInput.value = heightInput.value = String(n);
        read();
      };
    });
    sync();
  }

  /** Returns a Promise that resolves to the entered filename (without .sk) or null if cancelled. */
  function showNewSkriptModal() {
    return showModal("New script name (without .sk):", "Create", {
      showInput: true,
      inputPlaceholder: "e.g. welcome"
    }).then(function (result) {
      if (result === false || result === undefined) return null;
      var raw = typeof result === "string" ? result : "";
      var name = raw.trim().replace(/\.sk$/i, "");
      if (!name) return null;
      name = name.replace(/[^a-zA-Z0-9_\-\s]/g, "-").replace(/\s+/g, "-");
      return name || null;
    });
  }

  function hideModal() {
    var modal = el("editor-modal");
    if (modal) modal.classList.add("hidden");
    modalResolve = null;
    if (modalPreviousFocus) modalPreviousFocus.focus();
    modalPreviousFocus = null;
  }

  function switchToNodeEditor(skriptPath) {
    hideTextureEditor();
    nodeEditorActive = true;
    nodeSkriptPath = skriptPath;
    var pane = document.getElementById("editor-pane");
    var nodePane = document.getElementById("editor-node-pane");
    var nodePathEl = document.getElementById("editor-node-path");
    if (pane) {
      pane.classList.add("hidden");
      pane.setAttribute("aria-hidden", "true");
    }
    if (nodePane) {
      nodePane.classList.remove("hidden");
      nodePane.removeAttribute("aria-hidden");
      if (nodePathEl) nodePathEl.textContent = skriptPath || "New Skript (unsaved)";
    }
    updateNodeToggleVisibility();
    updateApplyButton();
    initNodeCanvas();
  }

  function switchToFileEditor() {
    hideTextureEditor();
    captureNodeChanges();
    var script = nodeSkriptPath;
    nodeEditorActive = false;
    nodeSkriptPath = null;
    var pane = document.getElementById("editor-pane");
    var nodePane = document.getElementById("editor-node-pane");
    if (nodePane) {
      nodePane.classList.add("hidden");
      nodePane.setAttribute("aria-hidden", "true");
    }
    if (pane) {
      pane.classList.remove("hidden");
      pane.removeAttribute("aria-hidden");
      if (script && openFiles[script]) {
        el("editor-path").textContent = script;
        showEditorContent(script, openFiles[script].content);
      }
    }
    updateNodeToggleVisibility();
    updateApplyButton();
  }

  function getCurrentOpenFilePath() {
    if (nodeEditorActive) return nodeSkriptPath;
    if (textureEditor && textureEditor.isOpen()) return textureEditor.currentPath();
    var pane = el("editor-pane");
    var ta = el("editor-content");
    if (pane && !pane.classList.contains("hidden") && ta && ta.dataset.path) return ta.dataset.path;
    var pathEl = el("editor-path");
    if (!pathEl || !pathEl.textContent) return null;
    return pathEl.textContent.trim() || null;
  }

  function loadFiles(path) {

    var q = "path=" + encodeURIComponent(path || "");
    return apiGet("/api/editor/files?" + q).then(function (r) { return r.json(); });
  }

  function loadFile(path) {

    var q = "path=" + encodeURIComponent(path);
    return apiGet("/api/editor/file?" + q).then(function (r) { return r.text(); });
  }

  function loadDiskState(path) {

    var q = "path=" + encodeURIComponent(path);
    return apiGet("/api/editor/file-state?" + q).then(function (r) { return r.json(); });
  }

  function base64FromBytes(bytes) {
    var binary = "";
    for (var i = 0; i < bytes.length; i += 0x8000) {
      binary += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    }
    return btoa(binary);
  }

  function bytesFromBase64(text) {
    var binary = atob(text);
    var bytes = new Uint8Array(binary.length);
    for (var i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return bytes;
  }

  function sameBytes(a, b) {
    if (!a || !b || a.length !== b.length) return false;
    for (var i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
    return true;
  }

  /**
   * Raw bytes of a file: { bytes, staged } or null when it does not exist. `diskOnly`
   * ignores a version this session has queued for approval.
   */
  function loadFileBytes(path, diskOnly) {
    var url = "/api/editor/file-bytes?path=" + encodeURIComponent(path) + (diskOnly ? "&diskOnly=1" : "");
    return request(url, undefined, true).then(function (res) {
      if (res.status === 404) return null;
      var staged = res.headers.get("x-editor-staged") === "1";
      var revision = res.headers.get("x-editor-revision");
      return res.arrayBuffer().then(function (buffer) {
        return { bytes: new Uint8Array(buffer), staged: staged, revision: revision };
      });
    });
  }

  function isImageEdit(edit) {
    return edit.kind === "image";
  }

  /** Has the PNG on disk moved away from the version this editor started from? */
  function imageChangedOnDisk(state, disk) {
    var bytes = disk && disk.bytes;
    // A version we queued that has since been approved in-game is ours, not an outside change.
    if (bytes && state.pending && sameBytes(bytes, state.pendingBytes)) return false;
    return state.baselineBytes ? !bytes || !sameBytes(bytes, state.baselineBytes) : !!bytes;
  }

  /** Images cannot be merged, so an outside change asks before overwriting instead of refusing. */
  function verifyImageUnchanged(path, state, edit) {
    return loadFileBytes(path, true).then(function (disk) {
      if (disk && disk.revision != null) edit.expectedRevision = disk.revision;
      else if (!disk) edit.expectedRevision = "missing";
      if (!imageChangedOnDisk(state, disk)) return;
      state.externalConflict = true;
      updateTextureSaveState(path);
      var message = disk
        ? path + " changed on disk since you opened it. Overwrite it with your edited version?"
        : path + " was deleted outside this editor. Save your edited version again?";
      return showModal(message, disk ? "Overwrite" : "Save").then(function (ok) {
        if (!ok) throw new Error("Not saved: " + path + " changed outside this editor.");
        state.baselineBytes = disk ? disk.bytes : null;
        state.isNew = !disk;
      });
    });
  }

  function verifyNoExternalChanges(edits) {

    // Image checks may prompt, so they run one at a time after the text checks.
    var images = edits.filter(isImageEdit);
    var texts = edits.filter(function (edit) { return !isImageEdit(edit); });
    return Promise.all(texts.map(function (edit) {
      var state = openFiles[edit.path];
      if (!state) throw new Error("File is no longer open.");
      return loadDiskState(edit.path).then(function (disk) {
        if (disk.success === false) throw new Error(disk.error || "Could not check the file on disk.");
        if (disk.revision != null) edit.expectedRevision = disk.revision;
        if (state.pending && disk.exists && disk.content === state.pendingContent) state.baseline = disk.content;
        var changed = window.CastledEditorState.hasExternalChange(state.baseline, disk);
        if (changed) {
          state.externalConflict = true;
          updateConflict();
          throw new Error(edit.path + " changed outside this editor. Compare your changes before applying.");
        }
      });
    })).then(function () {
      return images.reduce(function (chain, edit) {
        return chain.then(function () {
          var state = openFiles[edit.path];
          return state ? verifyImageUnchanged(edit.path, state, edit) : null;
        });
      }, Promise.resolve());
    });
  }

  /** Encodes the pixel snapshot of each image edit as PNG bytes (and base64 for the wire). */
  function prepareImageEdits(edits) {
    return Promise.all(edits.filter(isImageEdit).map(function (edit) {
      return window.CastledPng.encode(edit.width, edit.height, edit.rgba).then(function (bytes) {
        edit.bytes = bytes;
        edit.data = base64FromBytes(bytes);
      });
    }));
  }

  function wireEdit(edit) {
    var result = isImageEdit(edit)
      ? { path: edit.path, data: edit.data, encoding: "base64" }
      : { path: edit.path, content: edit.content };
    if (edit.expectedRevision != null) result.expectedRevision = edit.expectedRevision;
    return result;
  }

  function applyEdits(edits) {
    return prepareImageEdits(edits).then(function () {
      return verifyNoExternalChanges(edits);
    }).then(function () {
      return apiPostJson("/api/editor/apply", { edits: edits.map(wireEdit) });
    });
  }

  function normalizeFolderPath(path) {
    return String(path || "").replace(/\\/g, "/").replace(/^\/+|\/+$/g, "");
  }

  function rememberFolderPath(path) {
    var normalized = normalizeFolderPath(path);
    if (!inScope(normalized) || folderPathSet[normalized]) return false;
    folderPathSet[normalized] = true;
    folderIndexPaths.push(normalized);
    return true;
  }

  function rememberFolderChildren(basePath, folders) {
    var parent = normalizeFolderPath(basePath);
    (folders || []).forEach(function (name) {
      rememberFolderPath(parent ? parent + "/" + name : name);
    });
  }

  function folderPathScore(path, query) {
    var normalizedPath = normalizeFolderPath(path).toLowerCase();
    var normalizedQuery = normalizeFolderPath(query).toLowerCase();
    if (!normalizedQuery) return normalizedPath ? 700 + normalizedPath.split("/").length : 0;
    var baseName = normalizedPath.split("/").pop() || "";
    if (normalizedPath === normalizedQuery) return 0;
    if (baseName === normalizedQuery) return normalizedPath.indexOf("/") === -1 ? 1 : 2;
    if (normalizedPath.indexOf(normalizedQuery + "/") === 0) return 3 + normalizedPath.split("/").length;
    if (baseName.indexOf(normalizedQuery) === 0) return 40 + normalizedPath.split("/").length;
    if (normalizedPath.indexOf("/" + normalizedQuery + "/") >= 0) return 80 + normalizedPath.split("/").length;
    if (normalizedPath.indexOf(normalizedQuery) >= 0) return 120 + normalizedPath.indexOf(normalizedQuery);
    return 9999;
  }

  function getFolderJumpMatches(query) {
    var normalizedQuery = normalizeFolderPath(query);
    var results = folderIndexPaths
      .filter(function (path) {
        if (!path) return !normalizedQuery;
        if (!normalizedQuery) return path.slice(sessionBasePath.length).split("/").filter(Boolean).length <= 2;
        return folderPathScore(path, normalizedQuery) < 9999;
      })
      .sort(function (a, b) {
        var scoreDiff = folderPathScore(a, normalizedQuery) - folderPathScore(b, normalizedQuery);
        if (scoreDiff !== 0) return scoreDiff;
        var depthDiff = a.split("/").length - b.split("/").length;
        if (depthDiff !== 0) return depthDiff;
        return a.localeCompare(b);
      });
    return results.slice(0, 10);
  }

  function hideFolderJumpResults() {
    var resultsEl = el("editor-folder-jump-results");
    var input = el("editor-folder-jump-input");
    folderJumpMatches = [];
    folderJumpSelectedIndex = -1;
    if (resultsEl) {
      resultsEl.classList.add("hidden");
      resultsEl.innerHTML = "";
    }
    if (input) input.setAttribute("aria-expanded", "false");
  }

  function selectFolderJumpResult(index) {
    var resultsEl = el("editor-folder-jump-results");
    if (!resultsEl || !folderJumpMatches.length) return;
    if (index < 0) index = folderJumpMatches.length - 1;
    if (index >= folderJumpMatches.length) index = 0;
    folderJumpSelectedIndex = index;
    $$(".editor-folder-jump-option", resultsEl).forEach(function (row, rowIndex) {
      if (rowIndex === index) row.classList.add("active");
      else row.classList.remove("active");
    });
  }

  function goToFolderFromJump(path) {
    var normalized = normalizeFolderPath(path);
    var input = el("editor-folder-jump-input");
    if (sessionBasePath && normalized && !inScope(normalized)) normalized = sessionBasePath + "/" + normalized;
    navigateTo(normalized);
    if (input) input.value = "";
    hideFolderJumpResults();
  }

  function renderFolderJumpResults(query) {
    var input = el("editor-folder-jump-input");
    var resultsEl = el("editor-folder-jump-results");
    if (!input || !resultsEl) return;
    folderJumpMatches = getFolderJumpMatches(query);
    folderJumpSelectedIndex = folderJumpMatches.length ? 0 : -1;
    if (!folderJumpMatches.length) {
      var status = folderIndexRequest ? "Searching folders…" : folderIndexIncomplete ?
        "Some folders were skipped. Enter the full path to open one." : "No matching folders";
      resultsEl.innerHTML = "<div class=\"editor-folder-jump-empty\">" + status + "</div>";
      resultsEl.classList.remove("hidden");
      input.setAttribute("aria-expanded", "true");
      return;
    }
    resultsEl.innerHTML = "";
    folderJumpMatches.forEach(function (path, index) {
      var row = document.createElement("div");
      row.className = "editor-folder-jump-option" + (index === 0 ? " active" : "");
      row.setAttribute("role", "option");
      row.dataset.path = path;
      row.innerHTML =
        "<span class=\"editor-folder-jump-option-primary\">" +
          "<span class=\"editor-folder-jump-option-icon\">📁</span>" +
          "<span class=\"editor-folder-jump-option-path\">" + escapeHtml(path || getBreadcrumbRootLabel()) + "</span>" +
        "</span>" +
        "<span class=\"editor-folder-jump-option-kind\">" + (path === sessionBasePath ? "Root" : "Folder") + "</span>";
      row.addEventListener("mousedown", function (e) {
        e.preventDefault();
        goToFolderFromJump(path);
      });
      resultsEl.appendChild(row);
    });
    resultsEl.classList.remove("hidden");
    input.setAttribute("aria-expanded", "true");
  }

  function updateFolderJumpResults() {
    var input = el("editor-folder-jump-input");
    if (!input) return;
    renderFolderJumpResults(input.value || "");
  }

  // Request a single scoped snapshot on focus. Keep visited folders usable during IO.
  function buildFolderIndex() {
    if (folderIndexRequest || Date.now() < folderIndexExpires) return;
    var expires = Date.now() + 30000;
    folderIndexExpires = expires;
    folderIndexRequest = apiGet("/api/editor/folders").then(function (r) { return r.json(); }).then(function (data) {
      if (sessionEnded || expires !== folderIndexExpires) return;
      folderIndexIncomplete = !!data.truncated;
      if (!folderIndexIncomplete) {
        folderPathSet = Object.create(null);
        folderIndexPaths = [];
      }
      rememberFolderPath(sessionBasePath);
      data.folders.forEach(rememberFolderPath);
    }).catch(function () {
      folderIndexIncomplete = true;
      folderIndexExpires = 0;
    }).finally(function () {
      folderIndexRequest = null;
      if (!sessionEnded && document.activeElement === el("editor-folder-jump-input") &&
          !el("editor-folder-jump-results").classList.contains("hidden")) updateFolderJumpResults();
    });
  }

  function initFolderJump() {
    var input = el("editor-folder-jump-input");
    var resultsEl = el("editor-folder-jump-results");
    if (!input || !resultsEl || input.dataset.bound === "1") return;
    input.dataset.bound = "1";
    input.addEventListener("focus", function () {
      buildFolderIndex();
      updateFolderJumpResults();
    });
    input.addEventListener("input", function () {
      updateFolderJumpResults();
    });
    input.addEventListener("keydown", function (e) {
      if (e.key === "ArrowDown") {
        e.preventDefault();
        if (resultsEl.classList.contains("hidden")) updateFolderJumpResults();
        else selectFolderJumpResult(folderJumpSelectedIndex + 1);
        return;
      }
      if (e.key === "ArrowUp") {
        e.preventDefault();
        if (resultsEl.classList.contains("hidden")) updateFolderJumpResults();
        else selectFolderJumpResult(folderJumpSelectedIndex - 1);
        return;
      }
      if (e.key === "Enter") {
        var target = folderJumpMatches[folderJumpSelectedIndex] || normalizeFolderPath(input.value);
        if (target || target === "") {
          e.preventDefault();
          goToFolderFromJump(target);
        }
        return;
      }
      if (e.key === "Escape") {
        e.preventDefault();
        hideFolderJumpResults();
        input.blur();
      }
    });
    document.addEventListener("click", function (e) {
      if (!resultsEl.classList.contains("hidden") && !input.parentNode.contains(e.target)) hideFolderJumpResults();
    });
  }

  var ascending = true;

  function fileKind(name, folder) {
    if (folder) return ["folder", "Folder"];
    if (isImagePath(name)) return ["image", "PNG image"];
    if (/\.(zip|tgz|tar\.gz|rar)$/i.test(name)) return ["archive", "Archive"];
    if (/\.(ya?ml|sk|json|xml|toml|properties|mcmeta)$/i.test(name)) return ["code", name.split(".").pop().toUpperCase()];
    return ["file", name.includes(".") ? name.split(".").pop().toUpperCase() : "File"];
  }

  function fileRow(parent, name, folder) {
    var path = parent ? parent + "/" + name : name;
    var kind = fileKind(name, folder);
    var row = document.createElement("div");
    row.className = "file-tree-row file-tree-" + (folder ? "folder" : "file");
    row.dataset.path = path;
    row.classList.toggle("selected", selectedPaths.has(path));
    row.classList.toggle("modified", modifiedPaths.has(path));
    var checkbox = document.createElement("input");
    checkbox.type = "checkbox";
    checkbox.className = "file-tree-checkbox";
    checkbox.setAttribute("aria-label", "Select " + name);
    checkbox.checked = selectedPaths.has(path);
    checkbox.addEventListener("change", function () { toggleSelection(path); });
    var open = document.createElement("button");
    open.className = "row-open";
    open.title = name;
    open.innerHTML = '<svg class="icon" aria-hidden="true"><use href="#i-' + kind[0] + '"/></svg>';
    var label = document.createElement("span");
    label.className = "file-tree-name";
    label.textContent = name;
    open.appendChild(label);
    open.addEventListener("click", function () { if (folder) navigateTo(path); else openFile(path); });
    var type = document.createElement("span");
    type.className = "column-type";
    type.textContent = kind[1];
    var more = document.createElement("button");
    more.className = "icon-btn row-menu";
    more.setAttribute("aria-label", "Actions for " + name);
    more.textContent = "•••";
    more.addEventListener("click", function (event) {
      event.stopPropagation();
      var rect = more.getBoundingClientRect();
      showContextMenu({pageX: rect.right, pageY: rect.bottom}, path, folder);
    });
    row.addEventListener("contextmenu", function (event) {
      event.preventDefault();
      showContextMenu(event, path, folder);
    });
    row.append(checkbox, open, type, more);
    return row;
  }

  function renderFileTree(path, container) {
    var requestId = ++treeRequest;
    container.innerHTML = '<span class="file-tree-loading">Loading…</span>';
    return loadFiles(path).then(function (data) {
      if (requestId !== treeRequest || sessionEnded || path !== currentPath) return;
      if (data.error) throw new Error(data.error);
      container.innerHTML = "";
      var folders = data.folders || [], files = data.files || [];
      var collator = new Intl.Collator(undefined, { numeric: true, sensitivity: "base" });
      function sortNames(a, b) { return (ascending ? 1 : -1) * collator.compare(a, b); }
      rememberFolderChildren(path, folders);
      if (document.activeElement === el("editor-folder-jump-input")) updateFolderJumpResults();
      folders.sort(sortNames).forEach(function (name) { container.appendChild(fileRow(path, name, true)); });
      files.sort(sortNames).forEach(function (name) { container.appendChild(fileRow(path, name, false)); });
      var total = files.length + folders.length;
      if (el("file-count")) el("file-count").textContent = total + (total === 1 ? " item" : " items");
      if (!total) {
        var empty = document.createElement("div");
        empty.className = "file-tree-empty";
        empty.textContent = "This folder is empty. Create a file or drop one here to upload it.";
        container.appendChild(empty);
      }
      updateSelectAllState();
    }).catch(function (err) {
      if (requestId !== treeRequest || sessionEnded) return;
      container.innerHTML = '<span class="file-tree-error">' + escapeHtml(err.message) + "</span>";
    });
  }

  function toggleSelection(relPath) {
    if (selectedPaths.has(relPath)) selectedPaths.delete(relPath);
    else selectedPaths.add(relPath);
    var row = document.querySelector('.file-tree-row[data-path="' + cssEscape(relPath) + '"]');
    if (row) {
      var cb = row.querySelector(".file-tree-checkbox");
      cb.checked = selectedPaths.has(relPath);
      row.classList.toggle("selected", selectedPaths.has(relPath));
    }
    updateSelectionUI();
  }

  function clearSelection() {
    selectedPaths.clear();
    $$(".file-tree-row").forEach(function (row) {
      var cb = row.querySelector(".file-tree-checkbox");
      if (cb) cb.checked = false;
      row.classList.remove("selected");
    });
    updateSelectionUI();
  }

  function cssEscape(s) {
    if (window.CSS && CSS.escape) return CSS.escape(s);
    return s.replace(/["\\]/g, "\\$&");
  }

  function getSelectedPaths() {
    return Array.from(selectedPaths);
  }

  function updateSelectionUI() {
    var toolbar = el("editor-select-toolbar");
    var createActions = el("editor-create-actions");
    var selectionActions = el("editor-selection-actions");
    var count = el("editor-select-count");
    var n = selectedPaths.size;
    if (toolbar) toolbar.classList.remove("hidden");
    if (createActions) createActions.classList.toggle("hidden", n > 0);
    if (selectionActions) selectionActions.classList.toggle("hidden", n === 0);
    if (count) count.textContent = n + " selected";
    var folderWithItems = el("editor-toolbar-new-folder-with-items");
    if (folderWithItems) folderWithItems.textContent = "Group in folder";
    var renameBtn = el("editor-toolbar-rename");
    if (renameBtn) renameBtn.disabled = n !== 1;
    updateSelectAllState();
  }

  function updateSelectAllState() {
    var selAll = el("editor-select-all");
    if (!selAll) return;
    var rows = $$(".file-tree-row", el("file-tree-list"));
    var checkable = rows.map(function (r) { return r.dataset.path; }).filter(function (p) { return p; });
    var checked = checkable.filter(function (p) { return selectedPaths.has(p); });
    selAll.checked = checkable.length > 0 && checked.length === checkable.length;
    selAll.indeterminate = checked.length > 0 && checked.length < checkable.length;
  }

  function toggleSelectAll() {
    var selAll = el("editor-select-all");
    if (!selAll) return;
    var rows = $$(".file-tree-row", el("file-tree-list"));
    var checkable = rows.map(function (r) { return r.dataset.path; }).filter(function (p) { return p; });
    var selectedCount = checkable.filter(function (p) { return selectedPaths.has(p); }).length;
    var wantAll = selectedCount !== checkable.length || checkable.length === 0;
    rows.forEach(function (row) {
      var p = row.dataset.path;
      if (!p) return;
      var cb = row.querySelector(".file-tree-checkbox");
      if (wantAll) {
        selectedPaths.add(p);
        if (cb) cb.checked = true;
        row.classList.add("selected");
      } else {
        selectedPaths.delete(p);
        if (cb) cb.checked = false;
        row.classList.remove("selected");
      }
    });
    updateSelectionUI();
  }

  function escapeHtml(value) {
    return String(value).replace(/&/g, "&amp;").replace(/</g, "&lt;")
      .replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }

  function inScope(path) {
    return (!sessionBasePath || path === sessionBasePath || path.startsWith(sessionBasePath + "/"))
      && !path.split("/").some(function (part) { return part === ".." || part === "."; });
  }

  function getPathFromHash() {
    var hash = window.location.hash || "";
    var match = hash.match(/^#\/?(?:files|plugins)(?:\/(.*))?$/);
    if (!match) return sessionBasePath;
    try {
      var path = normalizeFolderPath(decodeURIComponent(match[1] || ""));
      return inScope(path) ? path : sessionBasePath;
    } catch (_) { return sessionBasePath; }
  }

  function fileHash() {
    return "#/files/" + currentPath.split("/").map(encodeURIComponent).join("/");
  }

  function setHashFromPath() {
    if (consoleActive) return;
    if (window.location.hash !== fileHash()) window.history.replaceState(null, "", window.location.pathname + fileHash());
  }

  function getBreadcrumbRootLabel() {
    return sessionBasePath || baseName(sessionRootPath) || "Server files";
  }

  function navigateTo(path) {
    path = normalizeFolderPath(path);
    if (!inScope(path)) path = sessionBasePath;
    currentPath = path;
    clearSelection();
    var breadcrumb = el("editor-breadcrumb");
    if (breadcrumb) {
      breadcrumb.innerHTML = "";
      function crumb(text, target) {
        var button = document.createElement("button");
        button.type = "button";
        button.className = "breadcrumb-item";
        button.textContent = text;
        button.addEventListener("click", function () { navigateTo(target); });
        breadcrumb.appendChild(button);
      }
      crumb(getBreadcrumbRootLabel(), sessionBasePath);
      var partial = sessionBasePath;
      path.slice(sessionBasePath.length).split("/").filter(Boolean).forEach(function (part) {
        partial = partial ? partial + "/" + part : part;
        crumb(part, partial);
      });
      breadcrumb.scrollLeft = breadcrumb.scrollWidth;
    }
    if (el("file-up")) el("file-up").disabled = path === sessionBasePath;
    renderFileTree(path, el("file-tree-list"));
    updateNodeToggleVisibility();
    setHashFromPath();
  }

  function openFile(relPath) {
    if (sessionEnded || (!inScope(relPath) && !openFiles[relPath]?.untitled)) return;
    if (isImagePath(relPath)) return openImageFile(relPath);
    if (nodeEditorActive) switchToFileEditor();
    imageOpenToken++;
    hideTextureEditor();
    closeFind();
    var requestId = ++textRequest;
    var existing = openFiles[relPath];
    var loaded = existing ? Promise.resolve(existing.content) : loadFile(relPath);
    return loaded.then(async function (content) {
      var disk = !existing && serverPendingCount > 0 ? await loadDiskState(relPath) : null;
      if (requestId !== textRequest || sessionEnded) return;
      if (!existing) {
        var pending = disk && disk.success !== false && (!disk.exists || disk.content !== content);
        openFiles[relPath] = { content: content, baseline: pending ? disk.content ?? null : content, dirty: false,
          pending: !!pending, pendingContent: pending ? content : null, externalConflict: false };
      }
      el("editor-path").textContent = existing?.untitled ? "Untitled" : relPath;
      el("editor-pane").classList.remove("hidden");
      showEditorContent(relPath, content);
      if (existing) refreshOpenFile(relPath, true);
    }).catch(function (err) {
      if (requestId === textRequest && !sessionEnded) showToast("Could not open " + relPath + ". " + err.message);
    });
  }

  function modeFor(path) {
    var extension = path.split(".").pop().toLowerCase();
    if (["yml", "yaml"].includes(extension)) return "yaml";
    if (["json", "mcmeta"].includes(extension)) return "application/json";
    if (["xml", "js", "properties"].includes(extension)) return extension === "js" ? "javascript" : extension;
    return "text/plain";
  }

  function showEditorContent(relPath, content, preserveView) {
    var ta = el("editor-content");
    var previousPath = ta.dataset.path || "";
    ta.value = content;
    ta.dataset.path = relPath;

    // Initialize CodeMirror if not already done
    if (!ta.CodeMirror) {
      var editor = CodeMirror.fromTextArea(ta, {
        mode: modeFor(relPath),
        theme: 'material-darker',
        lineNumbers: true,
        lineWrapping: true,
        indentUnit: 2,
        indentWithTabs: false,
        matchBrackets: true,
        autoCloseBrackets: true,
        extraKeys: {
          "Shift-Tab": outdentSelection
        },
        gutters: ["CodeMirror-linenumbers"]
      });
      ta.CodeMirror = editor;
      editor.on('change', function(instance, change) {
        var activePath = ta.dataset.path || "";
        if (window.CastledEditorState.recordChange(
          openFiles,
          modifiedPaths,
          activePath,
          instance.getValue(),
          change && change.origin
        )) updateApplyButton();
      });
    } else {
      // Update existing CodeMirror instance
      var editor = ta.CodeMirror;
      var selections = preserveView && previousPath === relPath ? editor.listSelections() : null;
      var scroll = preserveView && previousPath === relPath ? editor.getScrollInfo() : null;
      if (editor.setOption) editor.setOption("mode", modeFor(relPath));
      editor.setValue(content);
      if (editor.clearHistory) editor.clearHistory();
      if (editor.refresh) editor.refresh();
      if (selections) editor.setSelections(selections);
      if (scroll) editor.scrollTo(scroll.left, scroll.top);
    }

    updateApplyButton();
  }

  function outdentSelection(cm) {
    var lines = {};
    cm.listSelections().forEach(function (selection) {
      var from = selection.anchor.line < selection.head.line ||
        (selection.anchor.line === selection.head.line && selection.anchor.ch <= selection.head.ch)
        ? selection.anchor : selection.head;
      var to = from === selection.anchor ? selection.head : selection.anchor;
      var lastLine = to.line;
      // A selection ending at column zero does not include that final line.
      if (to.ch === 0 && lastLine > from.line) lastLine--;
      for (var line = from.line; line <= lastLine; line++) lines[line] = true;
    });

    cm.operation(function () {
      Object.keys(lines).map(Number).sort(function (a, b) { return b - a; }).forEach(function (lineNo) {
        var line = cm.getLine(lineNo) || "";
        var width = window.CastledEditorState.outdentWidth(line, cm.getOption("indentUnit"));
        if (width > 0) cm.replaceRange("", { line: lineNo, ch: 0 }, { line: lineNo, ch: width }, "+input");
      });
    });
  }

  function refreshOpenFile(path, notify) {
    var state = openFiles[path];
    if (!state) return Promise.resolve(false);
    if (state.untitled) return Promise.resolve(false);
    if (state.kind === "image") return refreshImageFile(path, state, notify);
    if (state.refreshPromise) return state.refreshPromise;
    state.refreshPromise = loadDiskState(path).then(function (disk) {
      if (sessionEnded || openFiles[path] !== state) return false;
      if (state.pending && disk.exists && disk.content === state.pendingContent) {
        state.baseline = disk.content;
        state.pending = false;
        state.pendingContent = null;
        state.externalConflict = false;
        updateApplyButton();
      }
      if (disk.success === false) throw new Error(disk.error || "Could not check this file.");
      var changed = window.CastledEditorState.hasExternalChange(state.baseline, disk);
      if (!changed) return false;

      if (state.dirty || state.pending) {
        state.externalConflict = true;
        updateConflict();
        if (notify) showToast(path + " changed outside this editor. Your edits are still here.");
        return false;
      }

      state.content = disk.content || "";
      state.baseline = disk.exists ? state.content : null;
      state.externalConflict = false;
      if (getCurrentOpenFilePath() === path) showEditorContent(path, state.content, true);
      if (notify) showToast("Reloaded external changes to " + path + ".");
      return true;
    }).catch(function (err) {
      if (notify) showToast("Could not check " + path + " for external changes: " + err.message);
      return false;
    }).finally(function () {
      state.refreshPromise = null;
    });
    return state.refreshPromise;
  }

  function refreshCurrentFile(notify) {
    var path = getCurrentOpenFilePath();
    if (!path || nodeEditorActive || openFiles[path]?.untitled || consoleActive) return;
    refreshOpenFile(path, notify);
  }

  function updateApplyButton() {
    updateConflict();
    updateDrafts();
    var btn = el("editor-apply-btn");
    var count = modifiedPaths.size;
    if (btn) {
      btn.disabled = applyInProgress || count === 0;
      btn.textContent = applyInProgress ? "Applying changes…" : count > 0 ? "Apply changes (" + count + ")" : "Apply changes";
    }
    var status = el("editor-save-status");
    if (status) {
      var pendingCount = pendingChanges();
      var parts = [];
      if (count) parts.push(count + " unsaved file" + (count === 1 ? "" : "s"));
      if (pendingCount) parts.push(pendingCount + " awaiting in-game approval");
      status.textContent = parts.join(" · ");
    }
  }

  function getActiveEditor() {
    var ta = el("editor-content");
    return (ta && ta.CodeMirror) ? ta.CodeMirror : null;
  }

  function openFind(mode) {
    var cm = getActiveEditor();
    if (!cm) return;
    var bar = el("editor-find-bar");
    if (!bar) return;
    var firstOpen = !findState;
    if (!findState) {
      findState = {
        query: "",
        caseSensitive: !!el("editor-find-case")?.classList.contains("active"),
        allMatches: [],
        currentIndex: -1,
        markers: [],
        currentMarker: null,
        term: null
      };
    }
    bar.classList.remove("hidden");
    var replaceRow = el("editor-replace-row");
    if (replaceRow) {
      if (mode === "replace") replaceRow.classList.remove("hidden");
      else replaceRow.classList.add("hidden");
    }
    var input = el("editor-find-input");
    if (firstOpen && input) {
      var sel = cm.getSelection();
      if (sel && sel.length <= 300 && sel.indexOf("\n") === -1) {
        input.value = sel;
      }
    }
    if (input) { input.focus(); input.select(); }
    refreshFindHighlights();
  }

  function closeFind() {
    var bar = el("editor-find-bar");
    if (bar) bar.classList.add("hidden");
    var wasOpen = !!findState;
    clearFindHighlights();
    findState = null;
    if (wasOpen) {
      var cm = getActiveEditor();
      if (cm) cm.focus();
    }
  }

  function clearFindHighlights() {
    if (!findState) return;
    findState.markers.forEach(function (m) { m.clear(); });
    if (findState.currentMarker) findState.currentMarker.clear();
    findState.markers = [];
    findState.currentMarker = null;
  }

  function updateFindCount() {
    var countEl = el("editor-find-count");
    if (!countEl) return;
    var total = findState ? findState.allMatches.length : 0;
    var loose = !!(findState && findState.term instanceof RegExp);
    if (total === 0) {
      countEl.textContent = findState && findState.query ? "No results" : "";
      countEl.title = "";
      return;
    }
    var current = findState.currentIndex >= 0 ? findState.currentIndex + 1 : 0;
    countEl.textContent = current + "/" + total + (loose ? " ~" : "");
    countEl.title = loose ? "No exact match - line breaks and spacing ignored." : "";
  }

  function collectSearchMatches(cursor) {
    var matches = [];
    while (cursor.findNext()) {
      matches.push({ from: cursor.from(), to: cursor.to() });
    }
    return matches;
  }

  // A literal search is what the user means almost every time, so it is the only
  // pass that decides which matches get shown. Only when it comes up empty does a
  // whitespace-tolerant pattern get a turn, which is what lets text copied out of
  // a folded YAML scalar - a message written across two lines but read back as
  // one - find the line it came from.
  function searchDocument(doc, query, caseSensitive) {
    var matches = collectSearchMatches(doc.getSearchCursor(query, null, !caseSensitive));
    if (matches.length > 0) return { matches: matches, term: query };
    var pattern = window.CastledEditorState.buildLooseFindPattern(query, caseSensitive);
    if (!pattern) return { matches: matches, term: query };
    var loose = collectSearchMatches(doc.getSearchCursor(pattern, null, false));
    return loose.length > 0 ? { matches: loose, term: pattern } : { matches: matches, term: query };
  }

  function refreshFindHighlights() {
    var cm = getActiveEditor();
    if (!cm || !findState) return;
    clearFindHighlights();
    var input = el("editor-find-input");
    var query = input ? input.value : "";
    findState.query = query;
    if (!query) {
      findState.allMatches = [];
      findState.term = null;
      findState.currentIndex = -1;
      updateFindCount();
      return;
    }
    var doc = cm.getDoc();
    var found = searchDocument(doc, query, findState.caseSensitive);
    findState.term = found.term;
    var matches = found.matches;
    findState.allMatches = matches;
    matches.forEach(function (m) {
      findState.markers.push(doc.markText(m.from, m.to, { className: "find-highlight" }));
    });
    if (findState.currentIndex >= matches.length) findState.currentIndex = matches.length - 1;
    if (findState.currentIndex < 0) findState.currentIndex = 0;
    gotoFindMatch(findState.currentIndex, true);
  }

  function gotoFindMatch(index, forward) {
    if (!findState || findState.allMatches.length === 0) {
      findState.currentIndex = -1;
      updateFindCount();
      return;
    }
    var total = findState.allMatches.length;
    var idx = index;
    if (forward) {
      if (idx >= total) idx = 0;
    } else {
      if (idx < 0) idx = total - 1;
    }
    findState.currentIndex = idx;
    var cm = getActiveEditor();
    if (!cm) return;
    var match = findState.allMatches[idx];
    var doc = cm.getDoc();
    if (findState.currentMarker) findState.currentMarker.clear();
    findState.currentMarker = doc.markText(match.from, match.to, { className: "find-highlight-current" });
    cm.setSelection(match.from, match.to);
    cm.scrollIntoView(match.to, 100);
    updateFindCount();
  }

  function findNextMatch() {
    if (!findState) return;
    if (findState.allMatches.length === 0) {
      refreshFindHighlights();
      return;
    }
    gotoFindMatch(findState.currentIndex + 1, true);
  }

  function findPrevMatch() {
    if (!findState) return;
    if (findState.allMatches.length === 0) {
      refreshFindHighlights();
      return;
    }
    gotoFindMatch(findState.currentIndex - 1, false);
  }

  function toggleFindCase() {
    if (!findState) return;
    findState.caseSensitive = !findState.caseSensitive;
    var btn = el("editor-find-case");
    if (btn) {
      btn.classList.toggle("active", findState.caseSensitive);
      btn.setAttribute("aria-pressed", findState.caseSensitive ? "true" : "false");
    }
    refreshFindHighlights();
  }

  function toggleReplaceRow() {
    var row = el("editor-replace-row");
    if (!row) return;
    row.classList.toggle("hidden");
    if (row.classList.contains("hidden")) {
      var fi = el("editor-find-input");
      if (fi) fi.focus();
    } else {
      var ri = el("editor-replace-input");
      if (ri) { ri.focus(); ri.select(); }
    }
  }

  function replaceCurrentMatch() {
    var cm = getActiveEditor();
    if (!cm || !findState || findState.allMatches.length === 0) return;
    var repl = el("editor-replace-input");
    var text = repl ? repl.value : "";
    var match = findState.allMatches[findState.currentIndex];
    if (!match) return;
    cm.getDoc().replaceRange(text, match.from, match.to);
    refreshFindHighlights();
  }

  function replaceAllMatches() {
    var cm = getActiveEditor();
    if (!cm || !findState || !findState.query) return;
    var repl = el("editor-replace-input");
    var text = repl ? repl.value : "";
    var cursor = cm.getDoc().getSearchCursor(findState.term || findState.query, null, !findState.caseSensitive);
    var count = 0;
    while (cursor.findNext()) {
      cursor.replace(text);
      count++;
    }
    if (count > 0) showToast("Replaced " + count + " occurrence" + (count === 1 ? "" : "s") + ".");
    refreshFindHighlights();
  }

  function onFindInputKeydown(e) {
    if (e.key === "Enter") {
      e.preventDefault();
      if (e.shiftKey) findPrevMatch();
      else findNextMatch();
    } else if (e.key === "Escape") {
      e.preventDefault();
      closeFind();
    } else if ((e.ctrlKey || e.metaKey) && e.key === "h") {
      e.preventDefault();
      toggleReplaceRow();
    } else if ((e.ctrlKey || e.metaKey) && e.key === "f") {
      e.preventDefault();
      var fi = el("editor-find-input");
      if (fi) { fi.focus(); fi.select(); }
    }
  }

  function onReplaceInputKeydown(e) {
    if (e.key === "Enter") {
      e.preventDefault();
      if (e.shiftKey) replaceAllMatches();
      else replaceCurrentMatch();
    } else if (e.key === "Escape") {
      e.preventDefault();
      closeFind();
    } else if ((e.ctrlKey || e.metaKey) && e.key === "h") {
      e.preventDefault();
      toggleReplaceRow();
    } else if ((e.ctrlKey || e.metaKey) && e.key === "f") {
      e.preventDefault();
      var fi = el("editor-find-input");
      if (fi) { fi.focus(); fi.select(); }
    }
  }

  function initFindBar() {
    var findInput = el("editor-find-input");
    if (findInput) {
      findInput.addEventListener("input", refreshFindHighlights);
      findInput.addEventListener("keydown", onFindInputKeydown);
    }
    var replaceInput = el("editor-replace-input");
    if (replaceInput) {
      replaceInput.addEventListener("keydown", onReplaceInputKeydown);
    }
    function wire(id, fn) {
      var btn = el(id);
      if (btn) btn.addEventListener("click", fn);
    }
    wire("editor-find-next", findNextMatch);
    wire("editor-find-prev", findPrevMatch);
    wire("editor-find-close", closeFind);
    wire("editor-find-case", toggleFindCase);
    wire("editor-find-toggle-replace", toggleReplaceRow);
    wire("editor-replace-one", replaceCurrentMatch);
    wire("editor-replace-all", replaceAllMatches);
  }

  function showContextMenu(e, path, isFolder) {
    var menu = el("editor-context-menu");
    if (!menu) return;
    menu.innerHTML = "";
    var isArchive = fileKind(path, isFolder)[0] === "archive";
    var items = [];
    if (!isFolder && isImagePath(path)) {
      items.push({ label: "Edit texture", fn: function () { openImageFile(path); } });
    } else if (!isFolder) {
      items.push({ label: "Open", fn: function () { openFile(path); } });
    } else {
      items.push({ label: "Open", fn: function () { navigateTo(path); } });
    }
    items.push({ sep: true });
    items.push({ label: "Rename", fn: function () { renamePaths([path]); } });
    items.push({ label: "Move", fn: function () { movePaths([path]); } });
    items.push({ label: "Duplicate", fn: function () { duplicatePaths([path]); } });
    items.push({ label: "Archive", fn: function () { archivePaths([path]); } });
    if (isArchive) items.push({ label: "Unarchive", fn: function () { unarchivePath(path); } });
    items.push({ label: "Download", fn: function () { downloadPaths([path]); } });
    items.push({ sep: true });
    items.push({ label: "Delete", danger: true, fn: function () { deletePaths([path]); } });

    items.forEach(function (item) {
      if (item.sep) {
        var sep = document.createElement("div");
        sep.className = "editor-context-menu-sep";
        menu.appendChild(sep);
        return;
      }
      var btn = document.createElement("button");
      btn.type = "button";
      btn.className = "editor-context-menu-item" + (item.danger ? " danger" : "");
      btn.textContent = item.label;
      btn.addEventListener("click", function () {
        hideContextMenu();
        item.fn();
      });
      menu.appendChild(btn);
    });

    menu.classList.remove("hidden");
    var mw = menu.offsetWidth || 160;
    var mh = menu.offsetHeight || 200;
    var x = Math.min(e.pageX, window.innerWidth - mw - 8);
    var y = Math.min(e.pageY, window.innerHeight - mh - 8);
    menu.style.left = Math.max(0, x) + "px";
    menu.style.top = Math.max(0, y) + "px";
    menu.dataset.path = path;
    menu.dataset.folder = isFolder ? "1" : "0";
  }

  function hideContextMenu() {
    var menu = el("editor-context-menu");
    if (menu) menu.classList.add("hidden");
  }

  // ——— Texture editor (PNG files) ———

  function isImagePath(path) {
    return /\.png$/i.test(path || "");
  }

  function getTextureEditor() {
    if (!textureEditor) {
      textureEditor = window.CastledTextureEditor.create(el("editor-texture-pane"), {
        onDocumentChange: function (session) { syncImageDirty(session.path); },
        toast: showToast
      });
    }
    return textureEditor;
  }

  function hideTextureEditor() {
    if (textureEditor && textureEditor.isOpen()) textureEditor.close();
  }

  /** Leaves the node editor (keeping its edits) without showing the text pane. */
  function leaveNodeEditor() {
    if (!nodeEditorActive) return;
    captureNodeChanges();
    nodeEditorActive = false;
    nodeSkriptPath = null;
    var nodePane = el("editor-node-pane");
    if (nodePane) {
      nodePane.classList.add("hidden");
      nodePane.setAttribute("aria-hidden", "true");
    }
    updateNodeToggleVisibility();
  }

  function syncImageDirty(path) {
    var state = openFiles[path];
    if (!state || state.kind !== "image") return;
    state.dirty = state.doc.stateId !== state.savedStateId;
    if (state.dirty) modifiedPaths.add(path);
    else modifiedPaths.delete(path);
    updateApplyButton();
    updateTextureSaveState(path);
  }

  function updateTextureSaveState(path) {
    var state = openFiles[path];
    if (!textureEditor || !state || state.kind !== "image" || textureEditor.currentPath() !== path) return;
    if (state.externalConflict) textureEditor.setSaveState("Changed on disk – applying will ask before overwriting", "conflict");
    else if (state.dirty) textureEditor.setSaveState(state.isNew ? "New file – not saved yet" : "Unsaved changes", "dirty");
    else if (state.pending) textureEditor.setSaveState("Awaiting in-game approval", "pending");
    else textureEditor.setSaveState("Saved", "saved");
  }

  /** Reads the animation settings of `<texture>.png.mcmeta` for the live preview, if there is one. */
  function loadAnimationMeta(path) {
    var metaName = baseName(path) + ".mcmeta";
    return loadFiles(dirOf(path)).then(function (data) {
      if ((data.files || []).indexOf(metaName) < 0) return null;
      return loadFile(path + ".mcmeta").then(function (text) {
        var anim = JSON.parse(text).animation;
        if (!anim || typeof anim !== "object") return null;
        return {
          frametime: anim.frametime > 0 ? anim.frametime : 1,
          frames: Array.isArray(anim.frames) ? anim.frames : null,
          height: anim.height > 0 ? anim.height : null
        };
      });
    }).catch(function () { return null; });
  }

  function newImageState(path, doc, baselineBytes, baselineImage, animation) {
    return {
      kind: "image",
      doc: doc,
      dirty: false,
      pending: false,
      pendingBytes: null,
      externalConflict: false,
      baselineBytes: baselineBytes,
      savedStateId: doc.stateId,
      isNew: !baselineBytes,
      session: { path: path, doc: doc, baseline: baselineImage, animation: animation }
    };
  }

  function openImageFile(relPath) {
    if (sessionEnded || !inScope(relPath)) return;
    ++textRequest;
    closeFind();
    leaveNodeEditor();
    el("editor-pane").classList.add("hidden");

    var editor = getTextureEditor();
    var openToken = ++imageOpenToken;
    var existing = openFiles[relPath];
    if (existing && existing.kind === "image") {
      editor.open(existing.session);
      updateTextureSaveState(relPath);
      refreshOpenFile(relPath, true);
      return Promise.resolve(existing);
    }
    editor.showPlaceholder(relPath, "Loading " + baseName(relPath) + "…");
    var bytesPromise = loadFileBytes(relPath, false).then(function (file) {
      if (!file) throw new Error("the file no longer exists.");
      // The version this session has queued for approval is shown, but the disk
      // version stays the baseline that saves are checked against.
      if (!file.staged) return { shown: file.bytes, disk: file.bytes };
      return loadFileBytes(relPath, true).then(function (disk) {
        return { shown: file.bytes, disk: disk ? disk.bytes : null, pending: file.bytes };
      });
    });
    return Promise.all([bytesPromise, loadAnimationMeta(relPath)]).then(function (results) {
      var files = results[0];
      return Promise.all([
        window.CastledPng.decode(files.shown),
        files.disk && files.disk !== files.shown ? window.CastledPng.decode(files.disk).catch(function () { return null; }) : null
      ]).then(function (images) {
        if (openToken !== imageOpenToken) return null;
        var shown = images[0];
        var doc = new window.CastledTexture.TextureDocument(shown.width, shown.height, shown.data);
        var baselineImage = files.disk === files.shown ? { width: shown.width, height: shown.height, data: shown.data } : images[1];
        var state = newImageState(relPath, doc, files.disk, baselineImage, results[1]);
        if (files.pending) {
          state.pending = true;
          state.pendingBytes = files.pending;
        }
        openFiles[relPath] = state;
        editor.open(state.session);
        syncImageDirty(relPath);
        return state;
      });
    }).catch(function (err) {
      if (openToken !== imageOpenToken) return null;
      editor.showPlaceholder(relPath, "Could not open " + baseName(relPath) + ": " + err.message);
      return null;
    });
  }

  function refreshImageFile(path, state, notify) {
    // Without byte reads every check would be announced in chat as a download.
    if (state.refreshPromise) return state.refreshPromise;
    state.refreshPromise = loadFileBytes(path, true).then(function (disk) {
      var bytes = disk && disk.bytes;
      if (bytes && state.pending && sameBytes(bytes, state.pendingBytes)) {
        // Our queued version was approved in-game.
        state.baselineBytes = bytes;
        state.pending = false;
        state.pendingBytes = null;
        state.isNew = false;
        state.externalConflict = false;
        updateApplyButton();
        updateTextureSaveState(path);
        return window.CastledPng.decode(bytes).then(function (image) {
          state.session.baseline = image;
          if (textureEditor && textureEditor.currentSession() === state.session) textureEditor.setBaseline(image);
          return false;
        });
      }
      if (!imageChangedOnDisk(state, disk)) return false;
      if (state.dirty || state.pending || !bytes) {
        state.externalConflict = true;
        updateTextureSaveState(path);
        if (notify) showToast(path + (bytes ? " changed" : " was deleted") + " outside this editor. Your version was kept; applying will ask before overwriting.");
        return false;
      }
      return window.CastledPng.decode(bytes).then(function (image) {
        // Swapped in as an undo step, so nothing drawn here is ever lost.
        state.doc.replacePixels("Reload from disk", image.width, image.height, image.data);
        state.savedStateId = state.doc.stateId;
        state.baselineBytes = bytes;
        state.externalConflict = false;
        state.session.baseline = image;
        if (textureEditor && textureEditor.currentSession() === state.session) textureEditor.setBaseline(image);
        syncImageDirty(path);
        if (notify) showToast("Reloaded external changes to " + path + ".");
        return true;
      });
    }).catch(function (err) {
      if (notify) showToast("Could not check " + path + " for external changes: " + err.message);
      return false;
    }).finally(function () {
      state.refreshPromise = null;
    });
    return state.refreshPromise;
  }

  /** "New PNG": asks for a name and size, then opens a transparent texture that is created on Apply. */
  function createPng(suggestedName) {
    var size = { width: 16, height: 16 };
    return showModal("New PNG texture in /" + (currentPath || ""), "Create", {
      showInput: true,
      inputValue: suggestedName || "texture.png",
      inputPlaceholder: "name.png",
      pngSize: size
    }).then(function (input) {
      if (input === false || input === undefined) return;
      var name = validEntryName(input);
      if (!name) return showToast("Enter a file name without slashes.");
      if (!/\.png$/i.test(name)) name += ".png";
      var path = currentPath ? currentPath + "/" + name : name;
      if (size.width * size.height > window.CastledPng.MAX_PIXELS) return showToast("Textures can be at most 4096×4096.");
      return loadFiles(currentPath).then(function (data) {
        if (openFiles[path] || (data.files || []).indexOf(name) >= 0 || (data.folders || []).indexOf(name) >= 0) {
          showToast(name + " already exists here. Choose another name, or open it to edit it.");
          return createPng(name);
        }
        var doc = new window.CastledTexture.TextureDocument(size.width, size.height);
        var state = newImageState(path, doc, null, null, null);
        // Unsaved until applied, even before anything is drawn: Apply creates the file.
        state.savedStateId = -1;
        openFiles[path] = state;
        syncImageDirty(path);
        return openImageFile(path);
      });
    }).catch(function (err) {
      showToast("Could not create the texture: " + err.message);
    });
  }

  // ——— File operations (rename / move / delete / duplicate / archive / unarchive / download) ———

  function fullPath(rel) {
    return currentPath ? currentPath + "/" + rel : rel;
  }

  function baseName(rel) {
    return rel.split("/").pop();
  }

  function dirOf(rel) {
    var i = rel.lastIndexOf("/");
    return i >= 0 ? rel.slice(0, i) : "";
  }

  function validEntryName(value) {
    var name = String(value || "").trim();
    if (!name || name === "." || name === ".." || /[\\/\0]/.test(name)) return null;
    return name;
  }

  function newUntitledFile() {
    ++textRequest;
    ++imageOpenToken;
    leaveNodeEditor();
    closeFind();
    var temporaryPath = "__untitled__" + (++untitledCounter);
    openFiles[temporaryPath] = {
      content: "",
      baseline: null,
      dirty: true,
      pending: false,
      externalConflict: false,
      untitled: true,
      directory: currentPath
    };
    modifiedPaths.add(temporaryPath);
    hideTextureEditor();
    el("editor-path").textContent = "Untitled";
    el("editor-pane").classList.remove("hidden");

    showEditorContent(temporaryPath, "");
    getActiveEditor()?.focus();
    updateApplyButton();
  }

  function createFolder() {
    return showModal("New folder name:", "Create folder", {
      showInput: true,
      inputPlaceholder: "folder name"
    }).then(function (input) {
      if (input === false || input === undefined) return;
      var name = validEntryName(input);
      if (!name) return showToast("Enter a folder name without slashes.");
      var path = currentPath ? currentPath + "/" + name : name;

      return apiPostJson("/api/editor/folder", { path: path }).then(function (res) {
        if (!res || !res.success) return showToast((res && res.error) || "Could not create folder.");
        renderFileTree(currentPath, el("file-tree-list"));
        showToast(res.staged ? (res.message || "Folder queued for approval.") : "Folder created.");
      }).catch(function (err) {
        showToast("Could not create folder: " + err.message);
      });
    });
  }

  function createFolderWithItems() {
    var paths = getSelectedPaths();
    if (paths.length === 0) return;
    return showModal("New folder name for " + paths.length + " selected item(s):", "Create and move", {
      showInput: true,
      inputPlaceholder: "folder name"
    }).then(function (input) {
      if (input === false || input === undefined) return;
      var name = validEntryName(input);
      if (!name) return showToast("Enter a folder name without slashes.");
      var folder = currentPath ? currentPath + "/" + name : name;
      return doFileOp("Create folder with items", paths, function () {
        return moveBatch(paths.map(function (path) {
          return { path: path, newPath: folder + "/" + baseName(path), overwrite: false };
        }));

      });
    });
  }

  function nameUntitledFiles() {
    var paths = Array.from(modifiedPaths).filter(function (path) {
      return openFiles[path] && openFiles[path].untitled;
    });
    var index = 0;

    function next() {
      if (index >= paths.length) return Promise.resolve(true);
      var temporaryPath = paths[index++];
      var state = openFiles[temporaryPath];
      if (!state) return next();
      return showModal("Name this new file before applying:", "Save file", {
        showInput: true,
        inputValue: "untitled.yml",
        inputPlaceholder: "filename.yml"
      }).then(function (input) {
        if (input === false || input === undefined) return false;
        var name = validEntryName(input);
        if (!name) {
          showToast("Enter a file name without slashes.");
          index--;
          return next();
        }
        var path = state.directory ? state.directory + "/" + name : name;
        if (openFiles[path]) {
          showToast("That file is already open. Choose another name.");
          index--;
          return next();
        }

        return loadDiskState(path).then(function (disk) {
          if (disk && disk.exists) {
            showToast("That file already exists. Choose another name.");
            index--;
            return next();
          }
          delete openFiles[temporaryPath];
          modifiedPaths.delete(temporaryPath);
          state.untitled = false;
          openFiles[path] = state;
          modifiedPaths.add(path);
          var ta = el("editor-content");
          if (ta && ta.dataset.path === temporaryPath) {
            ta.dataset.path = path;
            el("editor-path").textContent = path;
          }
          return next();
        });
      });
    }
    return next();
  }

  async function apiPostJson(path, body) {
    if (path === "/api/editor/find") return apiPost(path, body);
    if (closingSession) throw new Error("Session is closing.");
    fileOperations++;
    try {
      var result = await apiPost(path, body);
      queueVersion++;
      if (result.success && !result.staged) folderIndexExpires = 0;
      // The server can fold successive writes to the same file into one approval.
      if (Number.isInteger(result.queueSize)) serverPendingCount = result.queueSize;
      else if (result.staged && path !== "/api/editor/apply") serverPendingCount = pendingChanges() + 1;
      updateApplyButton();
      return result;
    } finally {
      fileOperations--;
    }
  }

  function hasDraftIn(paths) {
    var draft = Object.keys(openFiles).find(function (path) {
      return (modifiedPaths.has(path) || openFiles[path].pending) &&
        paths.some(function (target) { return path === target || path.startsWith(target + "/"); });
    });
    if (!draft) return false;
    showToast("Finish the changes to " + draft + " before changing it on disk.");
    return true;
  }

  function invalidateOpenPaths(paths) {
    // Even if the user starts editing during an in-flight operation, keep local work.
    paths = paths.filter(function (path) { return !hasDraftIn([path]); });
    paths.forEach(function (p) {
      if (modifiedPaths.has(p)) modifiedPaths.delete(p);
      if (openFiles[p]) delete openFiles[p];
      Object.keys(openFiles).forEach(function (op) {
        if (op.indexOf(p + "/") === 0) {
          if (modifiedPaths.has(op)) modifiedPaths.delete(op);
          delete openFiles[op];
        }
      });
    });
    updateApplyButton();
    var currentOpen = getCurrentOpenFilePath();
    if (currentOpen && paths.some(function (p) { return currentOpen === p || currentOpen.indexOf(p + "/") === 0; })) {
      backToFiles();
    }
  }

  function isSelectedSet() {
    return selectedPaths.size > 0;
  }

  function effectivePaths(explicit) {
    if (explicit && explicit.length > 0) return explicit;
    return getSelectedPaths();
  }

  function doFileOp(label, paths, opFn, keepSources) {

    var pathsSafe = effectivePaths(paths);
    if (pathsSafe.length > 128) {
      showToast("Select up to 128 items.");
      return Promise.resolve();
    }
    if (pathsSafe.length === 0) {
      showToast("Select at least one item first.");
      return Promise.resolve();
    }
    hideContextMenu();
    if (!keepSources && hasDraftIn(pathsSafe)) return Promise.resolve();
    return opFn(pathsSafe).then(function (res) {
      if (res && res.success) {
        clearSelection();
        renderFileTree(currentPath, el("file-tree-list"));
        if (!keepSources && !res.staged) invalidateOpenPaths(pathsSafe);
        showToast(res.staged ? res.message || "Queued for approval in game." : label + " complete.");
      } else {
        showToast((res && res.error) || label + " failed.");
      }
    }).catch(function (err) {
      showToast(label + " failed: " + err.message);
    });
  }

  function renamePaths(explicit) {
    var paths = effectivePaths(explicit);
    if (paths.length !== 1) {
      showToast("Rename works on a single item.");
      return;
    }
    var rel = paths[0];
    var dir = dirOf(rel);
    return showModal("Rename \u201C" + baseName(rel) + "\u201D to:", "Rename", {
      showInput: true,
      inputValue: baseName(rel),
      inputPlaceholder: "new name"
    }).then(function (newName) {
      if (!newName || typeof newName !== "string") return;
      var name = validEntryName(newName);
      if (!name) return showToast("Enter a name without slashes.");
      var newPath = dir ? dir + "/" + name : name;
      if (newPath === rel || hasDraftIn([newPath])) return;
      doFileOp("Rename", [rel], function () {
        return apiPostJson("/api/editor/rename", { path: rel, newPath: newPath, overwrite: false });
      });
    });
  }

  /** Resolve a typed path inside the granted root. */
  function resolveRelativePath(baseDir, input) {
    var raw = String(input).replace(/\\/g, "/").trim();
    if (!raw) return "";
    var segs = raw.split("/");
    var parts = baseDir ? baseDir.split("/") : [];
    for (var i = 0; i < segs.length; i++) {
      var s = segs[i];
      if (!s || s === ".") continue;
      if (s === "..") {
        if (parts.length > (sessionBasePath ? sessionBasePath.split("/").length : 0)) parts.pop();
        else return null;
      } else {
        parts.push(s);
      }
    }
    var path = parts.join("/");
    return inScope(path) ? path : null;
  }

  function movePaths(explicit) {
    var paths = effectivePaths(explicit);
    if (paths.length === 0) return;
    if (paths.length === 1) return moveSinglePath(paths[0]);
    return showModal("Move " + paths.length + " item(s) to folder (path inside the session):", "Move", {
      showInput: true,
      inputPlaceholder: "e.g. backups or Skript/scripts"
    }).then(function (dest) {
      if (!dest || typeof dest !== "string") return;
      var folder = resolveRelativePath(sessionBasePath, dest);
      if (folder === null) return showToast("Choose a folder inside this session.");
      doFileOp("Move", paths, function () {
        var moves = paths.map(function (p) {
          return { path: p, newPath: (folder ? folder + "/" : "") + baseName(p), overwrite: false };
        });
        if (hasDraftIn(moves.map(function (m) { return m.newPath; }))) return Promise.resolve({ success: false, error: "Save your drafts first." });
        return moveBatch(moves);
      });
    });
  }

  async function moveBatch(moves) {
    var completed = [];
    var staged = false;
    try {
      for (var move of moves) {
        var result = await apiPostJson("/api/editor/rename", move);
        if (!result.success) throw new Error(result.error || "Could not move " + move.path);
        staged = staged || result.staged;
        completed.push(move.path);
      }
      return { success: true, staged: staged };
    } catch (error) {
      if (completed.length && !staged) afterFileOp(completed, "");
      return { success: false, error: completed.length + " of " + moves.length + " moved. " + error.message };
    }
  }

  function moveSinglePath(rel) {
    var dir = dirOf(rel);
    var displayPath = "/" + rel;
    var locationEl = el("editor-modal-location");
    var previewTarget = function (val) {
      if (!locationEl) return;
      var raw = String(val || "").trim();
      if (!raw) {
        locationEl.classList.add("hidden");
        return;
      }
      var newRel = resolveRelativePath(dir, raw);
      if (newRel === null) {
        locationEl.textContent = "Choose a path inside this session.";
        locationEl.classList.add("editor-modal-location-error");
      } else if (!newRel) {
        locationEl.textContent = "Path is the current folder itself — no move.";
        locationEl.classList.add("editor-modal-location-error");
      } else {
        locationEl.textContent = "New location: " + "/" + newRel;
        locationEl.classList.remove("editor-modal-location-error");
      }
      locationEl.classList.remove("hidden");
    };
    return showModal(
      "Enter the new name and directory of this file or folder, relative to the current directory.\nCurrent location: " + displayPath,
      "Move", {
      showInput: true,
      inputValue: baseName(rel),
      inputPlaceholder: "e.g. backups/" + baseName(rel) + " or ../" + baseName(rel),
      onInput: previewTarget
    }).then(function (input) {
      if (!input || typeof input !== "string") return;
      var val = input.trim();
      if (!val) return;
      var newRel = resolveRelativePath(dir, val);
      if (newRel === null) {
        showToast("Choose a path inside this session.");
        return;
      }
      if (!newRel || newRel === rel || hasDraftIn([newRel])) return;
      doFileOp("Move", [rel], function () {
        return apiPostJson("/api/editor/rename", { path: rel, newPath: newRel, overwrite: false });
      });
    });
  }

  function deletePaths(explicit) {
    var paths = effectivePaths(explicit);
    if (paths.length === 0) return;

    if (hasDraftIn(paths)) return;
    return showModal("Delete " + paths.length + " item(s)? This cannot be undone.", "Delete", { files: paths }).then(function (ok) {
      if (!ok) return;
      hideContextMenu();
      return apiPostJson("/api/editor/delete", { paths: paths }).then(function (res) {
        if (res && res.success) {
          if (res.staged) showToast(res.message || "Delete queued for approval in game.");
          else afterFileOp(paths, "Delete complete.");
          return;
        }
        // Some items may still have been removed before the failure.
        refreshAfterPartialDelete(paths, res);

        var locked = (res && res.canDisable) || [];
        if (locked.length === 0) {
          showToast((res && res.error) || "Delete failed.");
          return;
        }
        return offerDisable(locked, res);
      });
    }).catch(function (err) {
      showToast("Delete failed: " + err.message);
    });
  }

  /**
   * Renaming a locked file to .disabled stops the server loading it next start, which
   * is usually the real goal. It only works when the lock is OneDrive's or the JAR is
   * not loaded — a JAR held open by the running JVM refuses the rename too, so lead
   * with the steps that always work and offer the rename as a long shot.
   */
  function offerDisable(locked, res) {
    var names = locked.join(", ");
    var message = ((res && res.error) || "The file is locked.") + "\n\n" +
      formatSteps(res && res.nextSteps) +
      "\nYou can also try renaming it to .disabled now — that works if the lock is OneDrive's " +
      "rather than the server's.";

    return showModal(message, "Try rename").then(function (ok) {
      if (!ok) return;
      return apiPostJson("/api/editor/delete", { paths: locked, mode: "disable" }).then(function (out) {
        if (out && out.success) {
          if (out.staged) return showToast("Disable queued for approval in game.");
          var renamed = (out.disabled || []).map(function (d) { return d.to; }).join(", ");
          afterFileOp(locked, "Disabled: " + (renamed || names) + " — delete it after the next restart.");
        } else {
          showModal(
            ((out && out.error) || "Could not rename the file either.") + "\n\n" + formatSteps(out && out.nextSteps),
            "OK"
          );
        }
      });
    });
  }

  function formatSteps(steps) {
    if (!steps || steps.length === 0) return "";
    return steps.map(function (s, i) { return (i + 1) + ". " + s; }).join("\n") + "\n";
  }

  function afterFileOp(paths, message) {
    clearSelection();
    renderFileTree(currentPath, el("file-tree-list"));
    invalidateOpenPaths(paths);
    showToast(message);
  }

  function refreshAfterPartialDelete(requested, res) {
    if (!res || !res.deleted) return;
    var stillThere = Object.create(null);
    (res.canDisable || []).forEach(function (p) { stillThere[p] = true; });
    var gone = requested.filter(function (p) { return !stillThere[p]; });
    if (gone.length === 0) return;
    clearSelection();
    renderFileTree(currentPath, el("file-tree-list"));
    invalidateOpenPaths(gone);
  }

  function duplicatePaths(explicit) {
    var paths = effectivePaths(explicit);
    if (paths.length === 0) return;
    doFileOp("Duplicate", paths, function () {
      return apiPostJson("/api/editor/duplicate", { paths: paths });
    }, true);
  }

  function archivePaths(explicit) {
    var paths = effectivePaths(explicit);
    if (paths.length === 0) return;
    var dest = (currentPath ? currentPath + "/" : "") + "archive.tar.gz";
    doFileOp("Archive", paths, function () {
      return apiPostJson("/api/editor/archive", { paths: paths, destination: dest });
    }, true);
  }

  function unarchivePath(path) {
    doFileOp("Unarchive", [path], function () {
      return apiPostJson("/api/editor/unarchive", { path: path });
    }, true);
  }

  function downloadName(disposition, paths) {
    // A single directory is still a TAR.GZ. The embedded panel supplies its name in filename*.
    var match = /filename\*=UTF-8''([^;]+)/i.exec(disposition) || /filename="?([^";]+)"?/i.exec(disposition);
    if (match) {
      try { return decodeURIComponent(match[1]); } catch (_) { /* Use the local name below. */ }
    }
    return paths.length === 1 ? baseName(paths[0]) : "archive.tar.gz";
  }

  function downloadPaths(explicit) {
    var paths = effectivePaths(explicit);
    if (paths.length === 0) return;

    hideContextMenu();
    showToast("Preparing download…");
    request("/api/editor/download", { paths: paths }).then(function (res) {
      var apiError = function () {
        return res.json().catch(function () { return null; }).then(function (err) {
          throw new Error((err && err.error) || ("Download failed (" + res.status + ")"));
        });
      };
      var contentType = res.headers.get("content-type") || "";
      if (!res.ok) {
        return apiError().then(function () { return null; });
      }
      var disposition = res.headers.get("content-disposition") || "";
      var filename = downloadName(disposition, paths);
      var asBlob = function (parts, type) {
        return new Blob(parts, { type: type });
      };
      if (contentType.indexOf("application/json") < 0) {
        // Streamed binary download.
        return res.blob().then(function (blob) {
          saveDownload(blob, filename);
          return { ok: true };
        });
      }
      // Legacy plugin: single base64 JSON blob.
      return res.json().then(function (data) {
        if (!data || !data.success || !data.data) {
          throw new Error((data && data.error) || "Download failed.");
        }
        var bytes = atob(data.data);
        var arr = new Uint8Array(bytes.length);
        for (var i = 0; i < bytes.length; i++) arr[i] = bytes.charCodeAt(i);
        saveDownload(asBlob([arr], data.archive ? "application/gzip" : "application/octet-stream"), data.filename || filename);
        return { ok: true };
      });
    }).then(function (done) {
      if (done) showToast("Download complete.");
    }).catch(function (err) {
      if (err && err.message === "The user aborted a request.") return;
      showToast("Download failed: " + err.message);
    });
  }

  function saveDownload(blob, filename) {
    var url = URL.createObjectURL(blob);
    var a = document.createElement("a");
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    setTimeout(function () { URL.revokeObjectURL(url); }, 1000);
  }

  function initDropUpload() {
    var overlay = el("editor-drop-overlay");
    var dragDepth = 0;
    var updateOverlay = function () {
      if (!overlay) return;
      var targetEl = el("editor-drop-target");
      if (targetEl) targetEl.textContent = "/" + (currentPath ? currentPath : "") || "/";
      overlay.classList.toggle("hidden", dragDepth === 0);
      overlay.classList.toggle("dragging-file", dragDepth > 0);
    };
    var hasFiles = function (e) {
      return e.dataTransfer && Array.prototype.indexOf.call(e.dataTransfer.types, "Files") >= 0;
    };
    document.addEventListener("dragenter", function (e) {
      if (!hasFiles(e) || consoleActive || sessionEnded) return;
      dragDepth++;
      updateOverlay();
    });
    document.addEventListener("dragover", function (e) {
      if (!hasFiles(e)) return;
      e.preventDefault();
    });
    document.addEventListener("dragleave", function (e) {
      if (!hasFiles(e)) return;
      dragDepth = Math.max(0, dragDepth - 1);
      updateOverlay();
    });
    document.addEventListener("drop", function (e) {

      if (!hasFiles(e)) return;
      e.preventDefault();
      dragDepth = 0;
      updateOverlay();
      if (consoleActive || sessionEnded) return;
      var files = Array.from(e.dataTransfer.files || []);
      if (files.length === 0) return;
      uploadFiles(files);
    });
    window.addEventListener("blur", function () {
      dragDepth = 0;
      updateOverlay();
    });
  }

  function readFileAsBase64(file) {
    return new Promise(function (resolve, reject) {
      var reader = new FileReader();
      reader.onload = function () {
        var result = String(reader.result || "");
        var idx = result.indexOf("base64,");
        resolve(idx >= 0 ? result.slice(idx + "base64,".length) : result);
      };
      reader.onerror = function () { reject(reader.error || new Error("Failed to read " + file.name)); };
      reader.readAsDataURL(file);
    });
  }

  function uploadFiles(files) {
    var destination = currentPath;
    if (files.length > 128 || files.reduce(function (total, file) { return total + file.size; }, 0) > 16 * 1024 * 1024) {
      showToast("Select up to 128 files and 16 MiB per upload.");
      return;
    }
    if (hasDraftIn(files.map(function (file) { return fullPath(file.name); }))) return;
    showToast("Uploading " + files.length + " file(s) to /" + (currentPath || "") + "…");
    return Promise.all(files.map(function (file) {
      return readFileAsBase64(file).then(function (data) {
        return { name: file.name, data: data };
      });
    })).then(function (payload) {
      return apiPostJson("/api/editor/upload", { dir: destination, files: payload });
    }).then(function (res) {
      if (res && res.success) {
        if (res.staged) return showToast(res.message || "Uploads queued for approval in game.");
        var uploaded = 0, extracted = 0, errors = 0;
        (res.results || []).forEach(function (r) {
          if (r.error) errors++;
          else if (r.extracted) extracted++;
          else uploaded++;
        });
        var parts = [];
        if (uploaded) parts.push(uploaded + " uploaded");
        if (extracted) parts.push(extracted + " extracted");
        if (errors) parts.push(errors + " failed");
        showToast(parts.length ? "Upload complete. " + parts.join(", ") + "." : "Upload complete.");
        renderFileTree(currentPath, el("file-tree-list"));
      } else {
        showToast((res && res.error) || "Upload failed.");
      }
    }).catch(function (err) {
      showToast("Upload failed: " + err.message);
    });
  }

  function initSelectionToolbar() {
    var selAll = el("editor-select-all");
    if (selAll) selAll.addEventListener("change", toggleSelectAll);
    function wire(id, fn) {
      var btn = el(id);
      if (btn) btn.addEventListener("click", fn);
    }
    wire("editor-toolbar-new-file", newUntitledFile);
    wire("editor-toolbar-new-folder", createFolder);
    wire("editor-toolbar-new-png", function () { createPng(); });
    wire("editor-toolbar-new-folder-with-items", createFolderWithItems);
    wire("editor-toolbar-archive", function () { archivePaths(); });
    wire("editor-toolbar-download", function () { downloadPaths(); });
    wire("editor-toolbar-move", function () { movePaths(); });
    wire("editor-toolbar-rename", function () { renamePaths(); });
    wire("editor-toolbar-duplicate", function () { duplicatePaths(); });
    wire("editor-toolbar-delete", function () { deletePaths(); });
    updateSelectionUI();
  }

  function nodeGraphToSkriptText() {
    var lines = [];
    var children = new Map();
    var attached = new Set();
    var nodes = new Map(nodeGraph.nodes.map(function (node) { return [node.id, node]; }));
    nodeGraph.connections.forEach(function (edge) {
      if (!children.has(edge.fromNode)) children.set(edge.fromNode, []);
      children.get(edge.fromNode).push(nodes.get(edge.toNode));
      attached.add(edge.toNode);
    });
    function visit(node, depth) {
      // Existing lines keep their exact whitespace. Only reparented or new nodes need reindentation.
      var indent = node.depth === depth ? node.indent : (nodeGraph.indent || "\t").repeat(depth);
      if (node.before) node.before.forEach(function (line) { lines.push(line); });
      lines.push(indent + node.content);
      (children.get(node.id) || []).forEach(function (child) { visit(child, depth + 1); });
    }
    nodeGraph.nodes.forEach(function (node) { if (!attached.has(node.id)) visit(node, 0); });
    return lines.concat(nodeGraph.tail || []).join(nodeGraph.newline || "\n");
  }

  function doApply() {
    // This includes naming/confirmation: repeated shortcuts must not replace the
    // active modal's resolver or start overlapping writes.
    if (applyInProgress || modalResolve || sessionEnded || closingSession) return;
    applyInProgress = true;
    updateApplyButton();
    return nameUntitledFiles().then(function (ready) {
      if (ready) return applyNamedChanges();
    }).catch(function (err) {
      showToast("Could not apply changes: " + err.message);
    }).finally(function () {
      applyInProgress = false;
      updateApplyButton();
    });
  }

  function captureNodeChanges() {
    if (nodeEditorActive && nodeSkriptPath && modifiedPaths.has(nodeSkriptPath)) {
      if (!openFiles[nodeSkriptPath]) openFiles[nodeSkriptPath] = { content: "", baseline: null, dirty: false, pending: false, externalConflict: false };
      openFiles[nodeSkriptPath].content = nodeGraphToSkriptText();
      openFiles[nodeSkriptPath].dirty = true;
    }
  }

  function applyNamedChanges() {
    captureNodeChanges();
    if (textureEditor) textureEditor.commitPending();
    var edits = [];
    modifiedPaths.forEach(function (path) {
      var state = openFiles[path];
      if (!state || !state.dirty) return;
      if (state.kind === "image") edits.push(imageEdit(path, state));
      else edits.push({ path: path, content: state.content });
    });
    if (edits.length === 0) return;
    if (edits.length > 128) return showToast("Apply up to 128 files at once.");
    var confirmed = edits.length > 1
      ? showModal("Apply changes to these " + edits.length + " files?", "Apply " + edits.length + " files", {
        files: edits.map(function (edit) { return edit.path; })
      })
      : Promise.resolve(true);
    return confirmed.then(function (ok) {
      if (!ok) return;
      return saveEdits(edits);
    });
  }

  /** A save request for a PNG: the flattened pixels as they are right now. */
  function imageEdit(path, state) {
    var doc = state.doc;
    return { path: path, kind: "image", stateId: doc.stateId, width: doc.width, height: doc.height, rgba: doc.composite() };
  }

  function acknowledgeImageEdit(edit, state, staged) {
    state.pending = !!staged;
    state.pendingBytes = staged ? edit.bytes : null;
    if (!staged) {
      state.baselineBytes = edit.bytes || null;
      state.isNew = false;
      state.session.baseline = { width: edit.width, height: edit.height, data: edit.rgba };
      if (textureEditor && textureEditor.currentSession() === state.session) textureEditor.setBaseline(state.session.baseline);
    }
    // Pixels painted after the snapshot was taken are still unsaved.
    state.savedStateId = edit.stateId;
    state.externalConflict = false;
    syncImageDirty(edit.path);
  }

  function acknowledgeEdits(edits, staged) {
    // The request owns a snapshot. Text entered after that snapshot is still
    // unsaved, even when its older version was successfully written or queued.
    captureNodeChanges();
    edits.forEach(function (edit) {
      var state = openFiles[edit.path];
      if (!state) return;
      if (isImageEdit(edit)) return acknowledgeImageEdit(edit, state, staged);
      if (!staged) state.baseline = edit.content;
      state.pending = !!staged;
      state.pendingContent = staged ? edit.content : null;
      state.externalConflict = false;
      state.dirty = state.content !== edit.content;
      if (state.dirty) modifiedPaths.add(edit.path);
      else modifiedPaths.delete(edit.path);
    });
    updateApplyButton();
  }

  function saveEdits(edits) {

    var created = edits.some(function (edit) {
      var state = openFiles[edit.path];
      return state && (state.kind === "image" ? state.isNew : state.baseline === null);
    });
    return applyEdits(edits).then(function (res) {
      if (res.success) {
        if (Array.isArray(res.pending)) {
          var queued = new Set(res.pending);
          acknowledgeEdits(edits.filter(function (edit) { return !queued.has(edit.path); }), false);
          acknowledgeEdits(edits.filter(function (edit) { return queued.has(edit.path); }), true);
        } else acknowledgeEdits(edits, res.staged);
        if (created && !res.staged) renderFileTree(currentPath, el("file-tree-list"));
        // Keep the active CodeMirror document untouched so Ctrl+S / Apply Changes
        // preserves the user's cursor, selection, and viewport.
        // The plugin decides whether the write landed or is waiting on approval, so
        // prefer its message over the session's `trusted` flag, which may be stale.
        if (res.staged) showToast(res.message || "Edits queued for approval in game.");
        else showToast(res.message || "Changes applied.");
      } else {
        if (Array.isArray(res.failed) && Array.isArray(res.pending)) {
          var failed = new Set(res.failed.map(function (entry) { return entry.path; }));
          var done = edits.filter(function (edit) { return !failed.has(edit.path); });
          acknowledgeEdits(done.filter(function (edit) { return !res.pending.includes(edit.path); }), false);
          acknowledgeEdits(done.filter(function (edit) { return res.pending.includes(edit.path); }), true);
          if (created) renderFileTree(currentPath, el("file-tree-list"));
        }
        if (res.conflict) edits.forEach(function (edit) { refreshOpenFile(edit.path, false); });
        showToast("Save failed. " + (res.message || res.error || "Check the server logs."));
      }
    }).catch(function (err) {
      showToast("Error: " + err.message);
    });
  }

  function showToast(msg) {
    var toast = el("editor-toast");
    if (!toast) return;
    toast.textContent = msg;
    toast.classList.remove("hidden");
    clearTimeout(toast._tid);
    toast._tid = setTimeout(function () { toast.classList.add("hidden"); }, 5000);
  }

  function onNodeToggleClick() {
    if (nodeEditorActive) return switchToFileEditor();
    if (!shouldShowNodeToggle()) return;
    var path = getCurrentOpenFilePath();
    if (path && /(^|\/)skript\/scripts\/.*\.sk$/i.test(path)) {
      openSkriptNodes(path);
      return;
    }
    var directory = /(^|\/)skript$/i.test(currentPath) ? fullPath("scripts") : currentPath;
    showNewSkriptModal().then(async function (name) {
      if (!name) return;
      var newPath = directory + "/" + name + ".sk";
      if (openFiles[newPath] || (await loadDiskState(newPath)).exists) {
        showToast("A script with this name already exists.");
        return;
      }
      openFiles[newPath] = { content: "on load:", baseline: null, dirty: true };
      modifiedPaths.add(newPath);
      openSkriptNodes(newPath);
    }).catch(function (error) { showToast(error.message); });
  }

  function nextNodeId() { return "n" + (++nodeIdCounter); }

  function addNode(type, content, x, y, commandMeta) {
    var node = { id: nextNodeId(), type: type, content: content || type + " ...", x: x, y: y };
    if (commandMeta) {
      if (commandMeta.commandDescription != null) node.commandDescription = commandMeta.commandDescription;
      if (commandMeta.commandUsage != null) node.commandUsage = commandMeta.commandUsage;
      if (commandMeta.commandPermission != null) node.commandPermission = commandMeta.commandPermission;
      if (commandMeta.commandExecutableBy != null) node.commandExecutableBy = commandMeta.commandExecutableBy;
    }
    nodeGraph.nodes.push(node);
    return node;
  }

  function addConnection(fromNodeId, toNodeId) {
    var toNode = nodeGraph.nodes.find(function (n) { return n.id === toNodeId; });
    if (!toNode || toNode.type === "trigger") return false;
    // A line can have only one parent. Reject cycles before the graph can become unsaveable.
    if (nodeGraph.connections.some(function (c) { return c.toNode === toNodeId; })) return false;
    var ancestor = fromNodeId;
    while (ancestor) {
      if (ancestor === toNodeId) return false;
      var edge = nodeGraph.connections.find(function (c) { return c.toNode === ancestor; });
      ancestor = edge && edge.fromNode;
    }
    nodeGraph.connections.push({ fromNode: fromNodeId, toNode: toNodeId });
    return true;
  }

  function removeConnection(fromNodeId, toNodeId) {
    nodeGraph.connections = nodeGraph.connections.filter(function (c) { return !(c.fromNode === fromNodeId && c.toNode === toNodeId); });
  }

  function getConnectionsForConnector(nodeId, connType) {
    if (connType === "output") return nodeGraph.connections.filter(function (c) { return c.fromNode === nodeId; });
    return nodeGraph.connections.filter(function (c) { return c.toNode === nodeId; });
  }

  function showLibrary() {
    var lib = el("editor-node-library");
    var insp = el("editor-node-inspector");
    if (lib) lib.classList.remove("hidden");
    if (insp) insp.classList.add("hidden");
  }

  function showInspector() {
    var lib = el("editor-node-library");
    var insp = el("editor-node-inspector");
    if (lib) lib.classList.add("hidden");
    if (insp) insp.classList.remove("hidden");
  }

  function updateInspectorFromNode(nodeId) {
    var node = nodeGraph.nodes.find(function (n) { return n.id === nodeId; });
    var pill = el("editor-node-inspector-type-pill");
    var presetSel = el("editor-node-inspector-preset");
    var labelTa = el("editor-node-inspector-label");
    if (!pill || !presetSel || !labelTa) return;
    if (!node) { pill.textContent = ""; presetSel.innerHTML = ""; labelTa.value = ""; return; }
    pill.textContent = node.type;
    pill.className = "editor-node-type-pill editor-node-type-" + node.type;
    var presets = NODE_PRESETS[node.type] || [];
    presetSel.innerHTML = "<option value=\"\">— Custom —</option>" + presets.map(function (p) { return "<option value=\"" + escapeHtml(p) + "\">" + escapeHtml(p) + "</option>"; }).join("");
    if (presets.indexOf(node.content || "") >= 0) presetSel.value = node.content;
    else presetSel.selectedIndex = 0;
    labelTa.value = node.content || "";
  }

  function applyInspectorLabel() {
    if (!selectedNodeId) return;
    var labelTa = el("editor-node-inspector-label");
    var node = nodeGraph.nodes.find(function (n) { return n.id === selectedNodeId; });
    if (!labelTa || !node) return;
    node.content = labelTa.value.trim() || node.type + " ...";
    renderNodeEditorCanvas();
    if (nodeSkriptPath) { modifiedPaths.add(nodeSkriptPath); updateApplyButton(); }
  }

  function selectNode(nodeId) {
    selectedNodeId = nodeId;
    showInspector();
    updateInspectorFromNode(nodeId);
    renderNodeEditorCanvas();
  }

  function nodeGraphToCanvasCoords(canvas, clientX, clientY) {
    var rect = canvas.getBoundingClientRect();
    return { x: clientX - rect.left + canvas.scrollLeft, y: clientY - rect.top + canvas.scrollTop };
  }

  function renderNodeEditorCanvas() {
    var canvas = el("editor-node-canvas");
    if (!canvas) return;
    var inner = el("editor-node-canvas-inner");
    var nodesContainer = el("editor-node-nodes");
    var svg = el("editor-node-connections");
    if (!inner) {
      inner = canvas.querySelector(".editor-node-canvas-inner");
      if (!inner) {
        inner = document.createElement("div");
        inner.id = "editor-node-canvas-inner";
        inner.className = "editor-node-canvas-inner";
        svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
        svg.id = "editor-node-connections";
        svg.setAttribute("class", "editor-node-connections");
        svg.setAttribute("aria-hidden", "true");
        nodesContainer = document.createElement("div");
        nodesContainer.id = "editor-node-nodes";
        nodesContainer.className = "editor-node-nodes";
        inner.appendChild(svg);
        inner.appendChild(nodesContainer);
        canvas.appendChild(inner);
      }
    }
    if (!nodesContainer) nodesContainer = inner.querySelector(".editor-node-nodes") || el("editor-node-nodes");
    if (!svg) svg = inner.querySelector(".editor-node-connections") || el("editor-node-connections");
    if (!nodesContainer || !svg) return;
    var minW = 2000, minH = 1500;
    if (nodeGraph.nodes.length > 0) {
      nodeGraph.nodes.forEach(function (n) { minW = Math.max(minW, n.x + 300); minH = Math.max(minH, n.y + 120); });
    }
    inner.style.minWidth = minW + "px";
    inner.style.minHeight = minH + "px";
    nodesContainer.style.minWidth = minW + "px";
    nodesContainer.style.minHeight = minH + "px";
    svg.setAttribute("width", minW);
    svg.setAttribute("height", minH);
    svg.style.width = minW + "px";
    svg.style.height = minH + "px";
    nodesContainer.innerHTML = "";
    if (nodeGraph.nodes.length === 0) {
      var placeholder = document.createElement("div");
      placeholder.className = "editor-node-canvas-placeholder";
      placeholder.textContent = "Drag Trigger, Condition, or Effect here — or open a .sk file to load its structure.";
      nodesContainer.appendChild(placeholder);
    }
    nodeGraph.nodes.forEach(function (node) {
      var box = document.createElement("div");
      box.className = "editor-node-box";
      box.dataset.nodeId = node.id;
      box.dataset.type = node.type;
      box.style.left = node.x + "px";
      box.style.top = node.y + "px";
      var body = "<div class=\"editor-node-box-header\"><span class=\"editor-node-box-type\">" + escapeHtml(node.type) + "</span></div>" +
        "<div class=\"editor-node-box-body\">" + escapeHtml((node.content || "").slice(0, 60)) + ((node.content || "").length > 60 ? "…" : "") + "</div>";
      var hasCommandOpts = node.commandDescription || node.commandUsage || node.commandPermission || node.commandExecutableBy;
      if (hasCommandOpts) {
        body += "<details class=\"editor-node-command-opts\"><summary>Command options</summary><div class=\"editor-node-command-opts-inner\">";
        if (node.commandDescription) body += "<div class=\"editor-node-opt\"><span class=\"editor-node-opt-label\">Description</span><span class=\"editor-node-opt-value\">" + escapeHtml(node.commandDescription) + "</span></div>";
        if (node.commandUsage) body += "<div class=\"editor-node-opt\"><span class=\"editor-node-opt-label\">Usage</span><span class=\"editor-node-opt-value\">" + escapeHtml(node.commandUsage) + "</span></div>";
        if (node.commandPermission) body += "<div class=\"editor-node-opt\"><span class=\"editor-node-opt-label\">Permission</span><span class=\"editor-node-opt-value\">" + escapeHtml(node.commandPermission) + "</span></div>";
        if (node.commandExecutableBy) body += "<div class=\"editor-node-opt\"><span class=\"editor-node-opt-label\">Executable by</span><span class=\"editor-node-opt-value\">" + escapeHtml(node.commandExecutableBy) + "</span></div>";
        body += "</div></details>";
      }
      body += (node.type !== "trigger" ? "<span class=\"editor-node-conn input\" data-conn=\"input\" data-node-id=\"" + escapeHtml(node.id) + "\" title=\"Drop connection here; click to disconnect\"></span>" : "") +
        "<span class=\"editor-node-conn output\" data-conn=\"output\" data-node-id=\"" + escapeHtml(node.id) + "\" title=\"Drag to connect; click to disconnect\"></span>" +
        "<button type=\"button\" class=\"editor-node-box-cog\" data-node-id=\"" + escapeHtml(node.id) + "\" title=\"Inspector\">⚙</button>";
      box.innerHTML = body;
      if (selectedNodeId === node.id) box.classList.add("selected");
      var isDisconnect = connectorDisconnectMode && connectorDisconnectMode.nodeId === node.id;
      box.querySelectorAll(".editor-node-conn").forEach(function (c) {
        if (isDisconnect && connectorDisconnectMode.conn === c.dataset.conn) c.classList.add("disconnect-mode");
      });
      nodesContainer.appendChild(box);
    });
    svg.innerHTML = "";
    var rect = canvas.getBoundingClientRect();
    nodeGraph.connections.forEach(function (conn) {
      var fromBox = nodesContainer.querySelector(".editor-node-box[data-node-id=\"" + conn.fromNode + "\"]");
      var toBox = nodesContainer.querySelector(".editor-node-box[data-node-id=\"" + conn.toNode + "\"]");
      var outConn = fromBox && fromBox.querySelector(".editor-node-conn.output");
      var inConn = toBox && toBox.querySelector(".editor-node-conn.input");
      if (!outConn || !inConn) return;
      var r1 = outConn.getBoundingClientRect();
      var r2 = inConn.getBoundingClientRect();
      var c1 = nodeGraphToCanvasCoords(canvas, r1.left + r1.width / 2, r1.top + r1.height / 2);
      var c2 = nodeGraphToCanvasCoords(canvas, r2.left + r2.width / 2, r2.top + r2.height / 2);
      var line = document.createElementNS("http://www.w3.org/2000/svg", "line");
      line.setAttribute("x1", c1.x);
      line.setAttribute("y1", c1.y);
      line.setAttribute("x2", c2.x);
      line.setAttribute("y2", c2.y);
      svg.appendChild(line);
    });
    if (connectionDragState && connectionDragState.pendingLine) {
      var pl = connectionDragState.pendingLine;
      var fromBox = nodesContainer.querySelector(".editor-node-box[data-node-id=\"" + connectionDragState.fromNode + "\"]");
      var outConn = fromBox && fromBox.querySelector(".editor-node-conn.output");
      if (outConn) {
        var r1 = outConn.getBoundingClientRect();
        var c1 = nodeGraphToCanvasCoords(canvas, r1.left + r1.width / 2, r1.top + r1.height / 2);
        pl.setAttribute("x1", c1.x);
        pl.setAttribute("y1", c1.y);
        pl.setAttribute("x2", connectionDragState.endX);
        pl.setAttribute("y2", connectionDragState.endY);
        svg.appendChild(pl);
      }
    }
    attachNodeCanvasEvents();
  }

  function attachNodeCanvasEvents() {
    var canvas = el("editor-node-canvas");
    var nodesContainer = el("editor-node-nodes");
    if (!canvas || !nodesContainer) return;
    $$(".editor-node-palette-btn").forEach(function (btn) {
      btn.ondragstart = function (e) {
        e.dataTransfer.setData("text/plain", JSON.stringify({ type: btn.dataset.type }));
        e.dataTransfer.effectAllowed = "copy";
      };
    });
    canvas.ondragover = function (e) {
      e.preventDefault();
      e.dataTransfer.dropEffect = "copy";
    };
    canvas.ondrop = function (e) {
      e.preventDefault();
      var raw = e.dataTransfer.getData("text/plain");
      if (!raw) return;
      var data;
      try { data = JSON.parse(raw); } catch (_) { return; }
      if (!["trigger", "condition", "effect"].includes(data?.type)) return;
      var coords = nodeGraphToCanvasCoords(canvas, e.clientX, e.clientY);
      var content = data.type === "trigger" ? "on load:" : data.type === "condition" ? "if condition:" : "effect";
      addNode(data.type, content, coords.x - 90, coords.y - 30);
      renderNodeEditorCanvas();
      if (nodeSkriptPath) { modifiedPaths.add(nodeSkriptPath); updateApplyButton(); }
    };
    canvas.onclick = function (e) {
      if (!e.target.closest(".editor-node-box")) {
        selectedNodeId = null;
        connectorDisconnectMode = null;
        showLibrary();
        renderNodeEditorCanvas();
      }
    };
    nodesContainer.querySelectorAll(".editor-node-box").forEach(function (box) {
      box.onmousedown = function (e) {
        if (e.target.classList.contains("editor-node-conn") || e.target.classList.contains("editor-node-box-cog")) return;
        e.preventDefault();
        var nodeId = box.dataset.nodeId;
        var node = nodeGraph.nodes.find(function (n) { return n.id === nodeId; });
        if (!node) return;
        nodeDragState = { nodeId: nodeId, startX: node.x, startY: node.y, mouseStartX: e.clientX, mouseStartY: e.clientY };
      };
      box.onclick = function (e) {
        if (e.target.classList.contains("editor-node-conn")) return;
        e.stopPropagation();
        selectNode(box.dataset.nodeId);
      };
    });
    nodesContainer.querySelectorAll(".editor-node-box-cog").forEach(function (btn) {
      btn.onclick = function (e) {
        e.preventDefault();
        e.stopPropagation();
        selectNode(btn.dataset.nodeId);
      };
    });
    nodesContainer.querySelectorAll(".editor-node-conn.output").forEach(function (conn) {
      conn.onmousedown = function (e) {
        e.preventDefault();
        e.stopPropagation();
        var nodeId = conn.dataset.nodeId;
        var canvas = el("editor-node-canvas");
        var coords = nodeGraphToCanvasCoords(canvas, e.clientX, e.clientY);
        var line = document.createElementNS("http://www.w3.org/2000/svg", "line");
        line.setAttribute("x1", coords.x);
        line.setAttribute("y1", coords.y);
        line.setAttribute("x2", coords.x);
        line.setAttribute("y2", coords.y);
        line.classList.add("pending");
        el("editor-node-connections").appendChild(line);
        connectionDragState = { fromNode: nodeId, pendingLine: line, endX: coords.x, endY: coords.y };
      };
    });
    nodesContainer.querySelectorAll(".editor-node-conn").forEach(function (conn) {
      conn.onclick = function (e) {
        e.preventDefault();
        e.stopPropagation();
        var nodeId = conn.dataset.nodeId;
        var connType = conn.dataset.conn;
        var conns = getConnectionsForConnector(nodeId, connType);
        if (conns.length === 0) return;
        if (connectorDisconnectMode && connectorDisconnectMode.nodeId === nodeId && connectorDisconnectMode.conn === connType) {
          conns.forEach(function (c) { removeConnection(c.fromNode, c.toNode); });
          connectorDisconnectMode = null;
          renderNodeEditorCanvas();
          if (nodeSkriptPath) { modifiedPaths.add(nodeSkriptPath); updateApplyButton(); }
        } else {
          connectorDisconnectMode = { nodeId: nodeId, conn: connType };
          renderNodeEditorCanvas();
        }
      };
    });
    nodesContainer.querySelectorAll(".editor-node-conn.input").forEach(function (conn) {
      conn.onmouseup = function (e) {
        e.preventDefault();
        if (!connectionDragState) return;
        var toNodeId = conn.dataset.nodeId;
        if (addConnection(connectionDragState.fromNode, toNodeId)) {
          if (connectionDragState.pendingLine && connectionDragState.pendingLine.parentNode)
            connectionDragState.pendingLine.parentNode.removeChild(connectionDragState.pendingLine);
          renderNodeEditorCanvas();
          if (nodeSkriptPath) { modifiedPaths.add(nodeSkriptPath); updateApplyButton(); }
        }
        connectionDragState = null;
      };
    });
  }

  function initNodeCanvas() {
    var canvas = el("editor-node-canvas");
    if (!canvas) return;
    if (!selectedNodeId) showLibrary();
    if (!window._nodeCanvasListenersAttached) {
      window._nodeCanvasListenersAttached = true;
      document.addEventListener("mousemove", onNodeCanvasMouseMove);
      document.addEventListener("mouseup", onNodeCanvasMouseUp);
      var clearBtn = el("editor-node-clear-selection");
      if (clearBtn) clearBtn.addEventListener("click", function () {
        selectedNodeId = null;
        connectorDisconnectMode = null;
        showLibrary();
        renderNodeEditorCanvas();
      });
      var labelTa = el("editor-node-inspector-label");
      if (labelTa) labelTa.addEventListener("input", applyInspectorLabel);
      if (labelTa) labelTa.addEventListener("change", applyInspectorLabel);
      var presetSel = el("editor-node-inspector-preset");
      if (presetSel) presetSel.addEventListener("change", function () {
        if (!selectedNodeId) return;
        var node = nodeGraph.nodes.find(function (n) { return n.id === selectedNodeId; });
        if (!node || !presetSel.value) return;
        node.content = presetSel.value;
        labelTa.value = node.content;
        renderNodeEditorCanvas();
        if (nodeSkriptPath) { modifiedPaths.add(nodeSkriptPath); updateApplyButton(); }
      });
    }
    renderNodeEditorCanvas();
  }

  function onNodeCanvasMouseMove(e) {
    if (nodeDragState) {
      var canvas = el("editor-node-canvas");
      var coords = nodeGraphToCanvasCoords(canvas, e.clientX, e.clientY);
      var dx = coords.x - nodeGraphToCanvasCoords(canvas, nodeDragState.mouseStartX, nodeDragState.mouseStartY).x;
      var dy = coords.y - nodeGraphToCanvasCoords(canvas, nodeDragState.mouseStartX, nodeDragState.mouseStartY).y;
      var node = nodeGraph.nodes.find(function (n) { return n.id === nodeDragState.nodeId; });
      if (node) { node.x = nodeDragState.startX + dx; node.y = nodeDragState.startY + dy; renderNodeEditorCanvas(); }
      return;
    }
    if (connectionDragState && connectionDragState.pendingLine) {
      var canvas = el("editor-node-canvas");
      var coords = nodeGraphToCanvasCoords(canvas, e.clientX, e.clientY);
      connectionDragState.endX = coords.x;
      connectionDragState.endY = coords.y;
      connectionDragState.pendingLine.setAttribute("x2", coords.x);
      connectionDragState.pendingLine.setAttribute("y2", coords.y);
    }
  }

  function onNodeCanvasMouseUp(e) {
    nodeDragState = null;
    if (connectionDragState && !e.target.classList.contains("editor-node-conn")) {
      if (connectionDragState.pendingLine && connectionDragState.pendingLine.parentNode)
        connectionDragState.pendingLine.parentNode.removeChild(connectionDragState.pendingLine);
      connectionDragState = null;
    }
  }

  function parseSkriptToStructureInBrowser(source) {
    // A command's options and trigger: are real lines in the tree. Comments and
    // blank lines travel with the following statement or remain at EOF.
    var root = { children: [], indent: "" };
    var stack = [root];
    var before = [];
    var unit = "";
    var count = 0;
    var newline = source.includes("\r\n") ? "\r\n" : "\n";
    for (var line of source.split(/\r?\n/)) {
      if (!line.trim() || line.trimStart().startsWith("#")) {
        before.push(line);
        continue;
      }
      var content = line.trimStart();
      var indent = line.slice(0, line.length - content.length);
      while (stack.length > 1 && indent.length <= stack[stack.length - 1].indent.length) stack.pop();
      var parent = stack[stack.length - 1];
      if (++count > 500 || stack.length > 64 || !indent.startsWith(parent.indent)) return null;
      if (!unit && indent) unit = indent.length <= 16 ? indent : "\t";
      var type = /^(on|command|every)\s/i.test(content) ? "trigger"
        : /^(if\s|else:)/i.test(content) ? "condition" : "effect";
      var node = { content: content, indent: indent, type: type, before: before, children: [] };
      before = [];
      if (/^command\s/i.test(parent.content)) {
        var option = /^(description|usage|permission|executable by):\s*(.*)$/i.exec(content);
        if (option) {
          var field = { description: "commandDescription", usage: "commandUsage",
            permission: "commandPermission", "executable by": "commandExecutableBy" }[option[1].toLowerCase()];
          parent[field] = option[2];
        }
      }
      parent.children.push(node);
      stack.push(node);
    }
    return { nodes: root.children, tail: before, indent: unit, newline: newline };
  }

  function openSkriptNodes(path) {
    var source = openFiles[path]?.content;
    if (typeof source !== "string") return;
    var structure = parseSkriptToStructureInBrowser(source);
    if (structure) structureToNodeGraph(structure);
    if (!structure || nodeGraphToSkriptText() !== source) {
      showToast("This script cannot be represented safely as nodes. Continue in the text editor.");
      return;
    }
    selectedNodeId = null;
    connectorDisconnectMode = null;
    switchToNodeEditor(path);
  }

  function structureToNodeGraph(data) {
    nodeGraph = { nodes: [], connections: [], tail: data.tail, indent: data.indent, newline: data.newline };
    nodeIdCounter = 0;
    var y = 40;
    function append(item, parent, depth) {
      var node = addNode(item.type, item.content, 40 + depth * 280, y, item);
      node.indent = item.indent || "";
      node.before = item.before;
      node.depth = depth;
      y += 100;
      if (parent) nodeGraph.connections.push({ fromNode: parent.id, toNode: node.id });
      (item.children || []).forEach(function (child) { append(child, node, depth + 1); });
    }
    data.nodes.forEach(function (item) { append(item, null, 0); });
  }

  function setView(consoleRequested) {
    consoleActive = Boolean(consoleRequested && consoleView);
    el("editor-workspace").classList.toggle("hidden", consoleActive);
    if (el("console-view")) el("console-view").classList.toggle("hidden", !consoleActive);
    if (el("nav-files")) {
      el("nav-files").setAttribute("aria-current", consoleActive ? "false" : "page");
      el("nav-console").setAttribute("aria-current", consoleActive ? "page" : "false");
    }
    if (consoleView) consoleView.activate(consoleActive);
    if (consoleActive) {
      hideContextMenu();
      closeGlobalFind();
      if (textureEditor) textureEditor.resetKeys();
    } else {
      getActiveEditor()?.refresh?.();
    }
  }

  function backToFiles() {
    textRequest++;
    imageOpenToken++;
    leaveNodeEditor();
    hideTextureEditor();
    closeFind();
    el("editor-pane").classList.add("hidden");
    el("editor-path").textContent = "";
    el("editor-content").dataset.path = "";
    updateNodeToggleVisibility();
  }

  var draftList = "";
  function updateDrafts() {
    var drafts = el("file-drafts");
    if (!drafts) return;
    var paths = Array.from(modifiedPaths);
    var signature = JSON.stringify(paths);
    if (signature === draftList) return;
    draftList = signature;
    drafts.hidden = !paths.length;
    drafts.replaceChildren(new Option("Unsaved files (" + paths.length + ")", ""));
    paths.forEach(function (path) {
      var label = openFiles[path]?.untitled ? path.replace("__untitled__", "Untitled ") : path;
      drafts.appendChild(new Option(label, path));
    });
  }

  function updateConflict() {
    var path = getCurrentOpenFilePath();
    var state = openFiles[path];
    if (el("conflict")) el("conflict").classList.toggle("hidden", !state?.externalConflict || state.kind === "image");
    if (path) document.querySelector('.file-tree-row[data-path="' + cssEscape(path) + '"]')?.classList.toggle("modified", modifiedPaths.has(path));
  }

  async function compareChanges() {
    var path = getCurrentOpenFilePath();
    var state = openFiles[path];
    if (!state) return;
    try {
      var disk = await loadDiskState(path);
      if (disk.success === false) throw new Error(disk.error || "Could not load this file.");
      if (sessionEnded || path !== getCurrentOpenFilePath() || state !== openFiles[path]) return;
      var dialog = el("compare-dialog");
      el("compare-path").textContent = path + (disk.exists ? "" : " (deleted on disk)");
      el("compare-disk").value = disk.content || "";
      el("compare-local").value = state.content;
      el("compare-discard").disabled = !disk.exists;
      function resolve(keep) {
        state.baseline = disk.exists ? disk.content : null;
        state.content = keep ? el("compare-local").value : disk.content;
        state.externalConflict = false;
        state.dirty = state.content !== state.baseline;
        if (state.dirty) modifiedPaths.add(path); else modifiedPaths.delete(path);
        showEditorContent(path, state.content, true);
        dialog.close();
        showToast(state.dirty ? "Working copy updated. Apply changes to save it." : "Disk version loaded.");
      }
      el("compare-discard").onclick = function () { resolve(false); };
      el("compare-keep").onclick = function () { resolve(true); };
      dialog.showModal();
    } catch (error) { showToast(error.message); }
  }

  function initPanel() {
    function on(id, action) { el(id)?.addEventListener("click", action); }
    el("panel-header")?.classList.remove("hidden");
    on("nav-files", function () { window.location.hash = fileHash(); setView(false); });
    on("nav-console", function () { if (consoleView) window.location.hash = "console"; });
    on("file-up", function () { navigateTo(dirOf(currentPath)); });
    on("file-refresh", function () { folderIndexExpires = 0; navigateTo(currentPath); refreshCurrentFile(true); });
    on("file-search", toggleGlobalFind);
    on("find-text", function () { openFind("find"); });
    on("conflict-compare", compareChanges);
    on("compare-cancel", function () { el("compare-dialog").close(); });
    on("files-back", backToFiles);
    el("file-drafts")?.addEventListener("change", function () {
      var path = this.value;
      this.value = "";
      if (!path) return;
      openFile(path);
    });
    on("name-sort", function () {
      ascending = !ascending;
      el("name-sort").setAttribute("aria-label", ascending ? "Name ascending" : "Name descending");
      el("name-sort").querySelector("use").setAttribute("href", ascending ? "#i-down" : "#i-up");
      renderFileTree(currentPath, el("file-tree-list"));
    });
    on("file-upload", function () { el("file-upload-input").click(); });
    el("file-upload-input")?.addEventListener("change", function () {
      var files = Array.from(this.files);
      this.value = "";
      if (files.length) uploadFiles(files);
    });
    setView(consoleActive);
  }

  function initWorkspace(openPath) {
    var sessionBlock = el("editor-session");
    var workspace = el("editor-workspace");
    var trustBanner = el("editor-trust-banner");
    if (!workspace || !sessionBlock) return;

    sessionBlock.classList.add("hidden");
    if (trustBanner) trustBanner.classList.toggle("hidden", trusted);
    var nodeToggle = el("editor-node-toggle");
    if (nodeToggle) {
      nodeToggle.addEventListener("click", onNodeToggleClick);
      updateNodeToggleVisibility();
    }
    initFolderJump();
    initSelectionToolbar();
    initDropUpload();

    var modalCancel = el("editor-modal-cancel");
    var modalConfirm = el("editor-modal-confirm");
    var modalBackdrop = document.querySelector(".editor-modal-backdrop");
    if (modalCancel) modalCancel.addEventListener("click", function () { if (modalResolve) { var r = modalResolve; modalResolve = null; r(false); } hideModal(); });
    if (modalConfirm) modalConfirm.addEventListener("click", function () {
      var inputEl = el("editor-modal-input");
      var value = (inputEl && !inputEl.classList.contains("hidden")) ? inputEl.value : true;
      if (modalResolve) { var r = modalResolve; modalResolve = null; r(value); }
      hideModal();
    });
    if (modalBackdrop) modalBackdrop.addEventListener("click", function () { if (modalResolve) { var r = modalResolve; modalResolve = null; r(false); } hideModal(); });
    var modalInput = el("editor-modal-input");
    if (modalInput) modalInput.addEventListener("keydown", function (e) {
      if (e.key === "Enter" && !e.isComposing && modalConfirm) {
        e.preventDefault();
        modalConfirm.click();
      }
    });

    initPanel();
    updateApplyButton();
    navigateTo(openPath && !window.location.hash ? dirOf(openPath) : getPathFromHash());
    el("editor-pane").classList.add("hidden");
    document.addEventListener("click", hideContextMenu);
    window.addEventListener("hashchange", function () {
      if (sessionEnded) return;
      setView(window.location.hash === "#console");
      if (!consoleActive) {
        var path = getPathFromHash();
        if (path !== currentPath) navigateTo(path);
      }
    });
  }

  // ——— Search in files (Ctrl+Shift+F) ———

  var globalFindState = null;

  function initGlobalFind() {
    var queryInput = el("editor-global-find-input");
    var replaceInput = el("editor-global-replace-input");
    if (queryInput) {
      queryInput.addEventListener("keydown", function (e) {
        if (e.key === "Enter" && !e.shiftKey) {
          e.preventDefault();
          runGlobalFind();
        }
      });
    }
    if (replaceInput) {
      replaceInput.addEventListener("keydown", function (e) {
        if (e.key === "Enter" && !e.shiftKey) e.preventDefault();
      });
    }
    var wire = function (id, fn) {
      var btn = el(id);
      if (btn) btn.addEventListener("click", fn);
    };
    wire("editor-global-find-go", runGlobalFind);
    wire("editor-global-find-case", toggleGlobalFindCase);
    wire("editor-global-replace-all", replaceGlobalAll);
    wire("editor-global-find-close", closeGlobalFind);
  }

  function openGlobalFind() {
    var panel = el("editor-global-find");
    if (!panel) return;
    globalFindState = {
      query: "",
      caseSensitive: !!el("editor-global-find-case")?.classList.contains("active"),
      files: [],
      resultCount: 0,
      truncated: false
    };
    panel.classList.remove("hidden");
    updateGlobalFindScope();
    var input = el("editor-global-find-input");
    // Pre-fill from the in-file find bar or the editor's current selection.
    if (input && !input.value) {
      var cm = getActiveEditor();
      var selection = cm ? cm.getSelection() : "";
      var existing = el("editor-find-input") ? el("editor-find-input").value : "";
      if (selection && selection.length <= 300 && selection.indexOf("\n") === -1) input.value = selection;
      else if (existing) input.value = existing;
    }
    if (input) { input.focus(); input.select(); }
    if (input && input.value) runGlobalFind();
  }

  function closeGlobalFind() {
    var panel = el("editor-global-find");
    if (panel) panel.classList.add("hidden");
    globalFindState = null;
  }

  function toggleGlobalFind() {
    if (globalFindState) {
      closeGlobalFind();
      return;
    }
    openGlobalFind();
  }

  function toggleGlobalFindCase() {
    if (!globalFindState) return;
    globalFindState.caseSensitive = !globalFindState.caseSensitive;
    var btn = el("editor-global-find-case");
    if (btn) {
      btn.classList.toggle("active", globalFindState.caseSensitive);
      btn.setAttribute("aria-pressed", globalFindState.caseSensitive ? "true" : "false");
    }
    if (globalFindState.query) runGlobalFind();
  }

  function updateGlobalFindScope() {
    var scope = el("editor-global-find-scope");
    if (scope) scope.textContent = "/" + (currentPath || "");
  }

  function setGlobalFindStatus(text, isError) {
    var status = el("editor-global-find-status");
    if (!status) return;
    status.textContent = text || "";
    status.classList.toggle("error", !!isError);
  }

  function runGlobalFind() {
    if (!globalFindState) return;
    var query = (el("editor-global-find-input") || {}).value || "";
    var search = globalFindState;
    var requestNumber = (search.requestNumber || 0) + 1;
    search.requestNumber = requestNumber;
    search.query = query;
    search.files = [];
    var results = el("editor-global-find-results");
    if (results) results.innerHTML = "";
    if (!query) {
      setGlobalFindStatus("Type something to search.");
      return;
    }
    updateGlobalFindScope();
    setGlobalFindStatus("Searching /" + (currentPath || "") + " …");
    apiPostJson("/api/editor/find", {
      dir: currentPath,
      query: query,
      caseSensitive: globalFindState.caseSensitive
    }).then(function (res) {
      if (globalFindState !== search || search.requestNumber !== requestNumber) return;
      if (!res || res.success === false) {
        setGlobalFindStatus((res && res.error) || "Search failed.", true);
        return;
      }
      globalFindState.files = (res.files || []).filter(function (f) { return f.hits; });
      globalFindState.resultCount = res.count | 0;
      globalFindState.truncated = !!res.truncated;
      renderGlobalFindResults();
    }).catch(function (err) {
      setGlobalFindStatus("Search failed: " + err.message, true);
    });
  }

  /** Builds the flagged search row markup (used by the render step below). */
  function globalFindHitRow(fileRel, hit) {
    var lineText = hit.text || "";
    var col = (hit.col | 0) - (hit.previewStart || 0);
    var len = hit.len | 0;
    var before = lineText.slice(0, col);
    var match = lineText.substring(col, Math.min(col + len, lineText.length));
    var after = lineText.slice(col + match.length);
    var row = document.createElement("div");
    row.className = "editor-global-hit";
    var open = document.createElement("button");
    open.type = "button";
    open.className = "editor-global-hit-open";
    open.innerHTML =
      '<span class="editor-global-hit-line">' + (hit.line + 1) + "</span>" +
      '<span class="editor-global-hit-text">' +
      escapeHtml(before) + '<mark class="editor-global-mark">' + escapeHtml(match) + "</mark>" + escapeHtml(after) +
      "</span>";
    open.title = "Open this file at the match";
    open.addEventListener("click", function () {
      openGlobalHit(fileRel, hit);
    });
    var replace = document.createElement("button");
    replace.type = "button";
    replace.className = "editor-find-btn editor-find-action editor-global-hit-replace";
    replace.textContent = "Replace";
    replace.title = "Replace just this occurrence";
    replace.addEventListener("click", function () {
      replaceGlobalHit(fileRel, hit);
    });
    row.appendChild(open);
    row.appendChild(replace);
    return row;
  }

  function renderGlobalFindResults() {
    var container = el("editor-global-find-results");
    if (!container || !globalFindState) return;
    container.innerHTML = "";
    var summary = globalFindState.resultCount + " result" + (globalFindState.resultCount === 1 ? "" : "s") +
      " in " + globalFindState.files.length + " file" + (globalFindState.files.length === 1 ? "" : "s");
    if (globalFindState.truncated) summary += " (showing the first hits)";
    setGlobalFindStatus(summary, false);

    globalFindState.files.forEach(function (file) {
      var group = document.createElement("div");
      group.className = "editor-global-file";
      var head = document.createElement("div");
      head.className = "editor-global-file-head";
      var name = document.createElement("button");
      name.type = "button";
      name.className = "editor-global-file-name";
      name.textContent = file.path + "  (" + file.count + ")";
      name.title = "Open " + file.path;
      name.addEventListener("click", function () { openGlobalHit(file.path, file.hits[0]); });
      head.appendChild(name);
      var replaceFileBtn = document.createElement("button");
      replaceFileBtn.type = "button";
      replaceFileBtn.className = "editor-find-btn editor-find-action";
      replaceFileBtn.textContent = "Replace file";
      replaceFileBtn.title = "Replace every occurrence in this file";
      replaceFileBtn.addEventListener("click", function () { replaceGlobalFile(file.path); });
      head.appendChild(replaceFileBtn);
      group.appendChild(head);
      (file.hits || []).forEach(function (hit) {
        group.appendChild(globalFindHitRow(file.path, hit));
      });
      container.appendChild(group);
    });
  }

  function jumpToGlobalHit(relPath, hit) {
    var attempts = 0;
    var tryJump = function () {
      var ta = el("editor-content");
      var cm = getActiveEditor();
      if (cm && ta.dataset.path === relPath) {
        var at = function (ch) { return { line: hit.line, ch: ch }; };
        var from = at(hit.col | 0);
        var to = at((hit.col | 0) + (hit.len | 0));
        cm.setCursor(from);
        cm.setSelection(from, to);
        cm.scrollIntoView({ from: from, to: to }, 100);
        cm.focus();
        return;
      }
      if (attempts++ < 25) setTimeout(tryJump, 80);
    };
    openFile(relPath);
    tryJump();
  }

  function openGlobalHit(relPath, hit) {
    if (!hit) return;
    jumpToGlobalHit(relPath, hit);
  }

  function globalReplaceWith() {
    var input = el("editor-global-replace-input");
    return input ? input.value : "";
  }

  function replaceGlobalHit(relPath, hit) {
    if (!globalFindState || hasDraftIn([relPath])) return;

    var offset = (hit.col | 0) - (hit.previewStart || 0);
    var full = (hit.text || "").substring(offset, offset + (hit.len | 0));
    if (full.length < (hit.len | 0)) full = globalFindState.query;
    apiPostJson("/api/editor/replace-one", {
      path: relPath,
      line: hit.line,
      start: hit.col | 0,
      end: (hit.col | 0) + (hit.len | 0),
      expect: full,
      replaceWith: globalReplaceWith()
    }).then(function (res) {
      if (!res || res.success === false) {
        showToast((res && res.error) || "Replace failed.");
      } else {
        showToast(res.staged ? "Replacement queued for approval in game." : "Replaced 1 occurrence.");
        invalidateOpenPaths([relPath]);
        runGlobalFind();
      }
    }).catch(function (err) {
      showToast("Replace failed: " + err.message);
    });
  }

  function replaceGlobalFile(relPath) {
    if (!globalFindState || hasDraftIn([relPath])) return;

    apiPostJson("/api/editor/replace-all", {
      path: relPath,
      query: globalFindState.query,
      caseSensitive: globalFindState.caseSensitive,
      replaceWith: globalReplaceWith()
    }).then(function (res) {
      var count = res && res.count ? res.count : 0;
      if (!res || res.success === false) {
        showToast((res && res.error) || "Replace failed.");
      } else if (res.staged) {
        showToast("Queued " + count + " replacement(s) for approval in game.");
      } else if (count === 0) {
        showToast("No occurrences left in " + baseName(relPath) + ".");
      } else {
        showToast("Replaced " + count + " occurrence(s) in " + baseName(relPath) + ".");
      }
      invalidateOpenPaths([relPath]);
      runGlobalFind();
    }).catch(function (err) {
      showToast("Replace failed: " + err.message);
    });
  }

  function replaceGlobalAll() {
    if (!globalFindState) return;

    var files = globalFindState.files.filter(function (f) { return (f.count | 0) > 0; });
    if (files.length === 0) {
      showToast("Nothing to replace.");
      return;
    }
    if (hasDraftIn(files.map(function (file) { return file.path; }))) return;
    var query = globalFindState.query;
    var sensitive = globalFindState.caseSensitive;
    var replaceWith = globalReplaceWith();
    var totalHits = 0;
    files.forEach(function (f) { totalHits += f.count | 0; });
    showModal(
      "Replace " + totalHits + " occurrence(s) of \u201C" + globalFindState.query + "\u201D with \u201C" +
      (replaceWith || "(nothing)") + "\u201D in " + files.length + " file(s)?",
      "Replace"
    ).then(function (confirmed) {
      if (!confirmed) return;
      var pathsChanged = [];
      var index = 0;
      var failures = 0;
      var queued = 0;
      setGlobalFindStatus("Replacing …");
      var next = function () {
        if (index >= files.length) {
          updateGlobalFindScope();
          var summary = [];
          if (queued) summary.push(queued + " file(s) queued for approval in game");
          if (pathsChanged.length > queued) summary.push((pathsChanged.length - queued) + " file(s) updated");
          if (failures) summary.push(failures + " failed");
          showToast(summary.length ? summary.join(", ") + "." : "No occurrences left.");
          invalidateOpenPaths(pathsChanged);
          runGlobalFind();
          return;
        }
        var file = files[index++];
        apiPostJson("/api/editor/replace-all", {
          path: file.path,
          query: query,
          caseSensitive: sensitive,
          replaceWith: replaceWith
        }).then(function (res) {
          if (!res || res.success === false) { failures++; }
          else if ((res.count | 0) > 0) {
            pathsChanged.push(file.path);
            if (res.staged) queued++;
          }
        }).catch(function () { failures++; }).then(next);
      };
      next();
    });
  }

  function init() {
    if (!parseUrl()) { showSessionEnded(false); return; }
    var sessionBlock = el("editor-session");
    var workspace = el("editor-workspace");
    if (!sessionBlock && !workspace) return;


    var applyBtn = el("editor-apply-btn");
    if (applyBtn) applyBtn.addEventListener("click", doApply);
    var closeBtn = el("editor-close-session");
    if (closeBtn) closeBtn.addEventListener("click", closeEditorSession);
    initFindBar();
    initGlobalFind();
    document.addEventListener("keydown", function (e) {
      if (e.key === "Escape") {
        if (modalResolve) {
          e.preventDefault();
          var resolve = modalResolve;
          hideModal();
          resolve(false);
          return;
        }
        if (globalFindState) {
          e.preventDefault();
          closeGlobalFind();
          return;
        }
        if (findState) {
          e.preventDefault();
          closeFind();
          return;
        }
      }
      // Drawing shortcuts while a texture is open (never while a dialog is waiting for an answer).
      if (!consoleActive && !modalResolve && textureEditor && textureEditor.isOpen() && textureEditor.handleKeydown(e)) return;
      if (consoleActive || sessionEnded || el("compare-dialog")?.open) return;
      if ((e.ctrlKey || e.metaKey) && e.shiftKey && (e.key === "f" || e.key === "F")) {
        e.preventDefault();
        toggleGlobalFind();
        return;
      }
      if ((e.ctrlKey || e.metaKey) && e.key === "f") {
        var cm = getActiveEditor();
        if (cm && cm.hasFocus()) {
          e.preventDefault();
          openFind("find");
          return;
        }
      }
      if ((e.ctrlKey || e.metaKey) && e.key === "h") {
        var cm2 = getActiveEditor();
        if (cm2 && cm2.hasFocus()) {
          e.preventDefault();
          openFind("replace");
          return;
        }
      }
      if ((e.metaKey || e.ctrlKey) && e.shiftKey && (e.key === "G" || e.key === "g")) {
        var folderJumpInput = el("editor-folder-jump-input");
        var visibleWorkspace = el("editor-workspace");
        if (folderJumpInput && visibleWorkspace && !visibleWorkspace.classList.contains("hidden")) {
          e.preventDefault();
          folderJumpInput.focus();
          folderJumpInput.select();
          updateFolderJumpResults();
          return;
        }
      }
      if ((e.ctrlKey || e.metaKey) && e.key === "s") {
        e.preventDefault();
        var workspace = el("editor-workspace");
        if (workspace && !workspace.classList.contains("hidden")) doApply();
      }
    });
    document.addEventListener("keyup", function (e) {
      if (textureEditor) textureEditor.handleKeyup(e);
    });
    document.addEventListener("paste", function (e) {
      if (!consoleActive && !modalResolve && textureEditor && textureEditor.isOpen()) textureEditor.handlePaste(e);
    });
    window.addEventListener("blur", function () {
      if (textureEditor) textureEditor.resetKeys();
    });
    // Unsaved work lives only in this tab; ask before a reload or close throws it away.
    window.addEventListener("beforeunload", function (e) {
      if (!modifiedPaths.size) return;
      e.preventDefault();
      e.returnValue = "";
    });
    window.addEventListener("focus", function () { if (!sessionEnded) { refreshCurrentFile(true); checkSessionStatus(); } });
    document.addEventListener("visibilitychange", function () {
      if (!document.hidden && !sessionEnded) { refreshCurrentFile(true); checkSessionStatus(); }
    });


    loadSession().then(function (data) {
      if (sessionEnded) return;
      if (data.console && window.ServerConsole) {
        consoleView = window.ServerConsole.create(document, apiGet, apiPost);
        consoleView.setCommands(data.consoleCommands === true);
        el("nav-console").classList.remove("hidden");
        consoleActive = window.location.hash === "#console";
      }
      var openPath = data.openPath && !consoleActive && inScope(data.openPath) ? data.openPath : null;
      initWorkspace(openPath);
      if (openPath) openFile(openPath);
      if (typeof window.setInterval === "function") sessionStatusTimer = window.setInterval(function () {
        if (!document.hidden) checkSessionStatus();
      }, 15000);
    }).catch(function (err) {
      if (sessionEnded) return;
      if (sessionBlock) {
        sessionBlock.classList.remove("hidden");

        var help = el("session-error");
        if (help) help.textContent = err.message;
      }
    });
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }
})();
