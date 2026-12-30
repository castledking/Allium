const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const test = require("node:test");

const source = fs.readFileSync(__dirname + "/../../main/resources/panel/editor.js", "utf8");
const flush = async () => { for (let i = 0; i < 5; i++) await new Promise(setImmediate); };

// Run the real editor handlers with a small DOM/CodeMirror adapter. The fake API
// stores files separately from the browser cache, so reopening a fresh session
// verifies persistence rather than just checking the current document's text.
function createEditor(disk, options = {}) {
  function element() {
    const classes = new Set();
    const listeners = {};
    return {
      dataset: {}, value: "", textContent: "", innerHTML: "", disabled: false, children: [],
      classList: {
        add: (...names) => names.forEach((name) => classes.add(name)),
        remove: (...names) => names.forEach((name) => classes.delete(name)),
        contains: (name) => classes.has(name),
        toggle(name, enabled) { if (enabled) classes.add(name); else classes.delete(name); },
      },
      addEventListener: (name, handler) => (listeners[name] ||= []).push(handler),
      dispatch(name, event = {}) { (listeners[name] || []).forEach((handler) => handler(event)); },
      querySelector: () => null, querySelectorAll: () => [],
      appendChild(child) { this.children.push(child); },
      replaceChildren() { this.children = []; },
      focus() {}, select() {}, setAttribute() {}, removeAttribute() {},
    };
  }
  const ids = ["editor-session", "editor-workspace", "editor-pane", "editor-path", "editor-content",
    "editor-apply-btn", "editor-toast", "file-tree-list", "editor-modal", "editor-modal-message",
    "editor-modal-input", "editor-modal-location", "editor-modal-files", "editor-modal-confirm", "editor-modal-cancel",
    "editor-save-status", "editor-node-inspector-label", "editor-close-session", "editor-session-closed",
    "editor-server-name", "editor-server-icon", "editor-global-find", "editor-global-find-case",
    "editor-global-find-input", "editor-global-replace-input", "editor-global-replace-all",
    "editor-global-find-results", "editor-global-find-status", "editor-trust-banner",
    "editor-folder-jump-input", "editor-folder-jump-results", "file-refresh"];
  const elements = Object.fromEntries(ids.map((id) => [id, element()]));
  elements["editor-modal"].classList.add("hidden");
  elements["editor-session-closed"].classList.add("hidden");
  const document = Object.assign(element(), {
    readyState: "loading", hidden: false,
    getElementById: (id) => elements[id] || null,
    createElement: element,
  });
  const requests = [];
  const calls = [];
  const pending = [];
  let closeRequests = 0;
  let documentText = "";
  let change;
  const cm = {
    on(name, handler) { if (name === "change") change = handler; },
    getValue: () => documentText,
    setValue(value) { documentText = value; change?.(cm, { origin: "setValue" }); },
    edit(value) { documentText = value; change(cm, { origin: "+input" }); },
    listSelections: () => [{ anchor: { line: 0, ch: 2 }, head: { line: 0, ch: 2 } }],
    getScrollInfo: () => ({ left: 0, top: 40 }),
    setSelections() {}, scrollTo() {}, focus() {}, hasFocus: () => true,
  };
  const context = vm.createContext({
    document, console, URLSearchParams, Set, Promise,
    // Toast timers should not keep the test process alive.
    setTimeout: () => 1, clearTimeout() {},
    CodeMirror: { fromTextArea(ta) { documentText = ta.value; return cm; } },
    fetch: async (url, init = {}) => {
      const parsed = new URL(url, "http://editor.test");
      calls.push({ url: parsed, ...init });
      const path = parsed.searchParams.get("path");
      let data;
      if (parsed.pathname.endsWith("/session")) data = options.closed
        ? { valid: false, closed: true } : { valid: true, trusted: !options.staged, pending: options.serverPendingCount || 0, branding: options.branding, basePath: options.basePath, openPath: options.openPath, console: options.console };
      else if (parsed.pathname.endsWith("/session/close")) { closeRequests++; data = { success: true }; }
      else if (parsed.pathname.endsWith("/files")) data = { folders: [], files: [] };
      else if (parsed.pathname.endsWith("/folders")) data = await options.folders();
      else if (parsed.pathname.endsWith("/file-state")) data = { exists: path in disk, content: disk[path] ?? null, revision: options.revision };
      else if (parsed.pathname.endsWith("/file")) data = disk[path];
      else if (parsed.pathname.endsWith("/file-bytes")) return {
        ok:true,
        headers:{get: key => key === "x-editor-revision" ? options.revision : null},
        arrayBuffer:async () => new Uint8Array([1,2,3]).buffer
      };
      else if (parsed.pathname.endsWith("/apply")) {
        assert.equal(parsed.searchParams.has("token"), false);
        const edits = JSON.parse(init.body).edits;
        requests.push(edits);
        const finish = () => {
          if (options.partial) return {success:false, failed:[{path:"B.yml",error:"Locked"}], pending:[], message:"Locked"};
          if (!options.staged && !options.dropWrites && !options.fail) {
            for (const edit of edits) disk[edit.path] = edit.content;
          }
          return options.fail ? { success: false, message: "Write failed" }
            : { success: true, staged: !!options.staged };
        };
        data = options.delay ? await new Promise((resolve) => pending.push(() => resolve(finish()))) : finish();
      } else if (parsed.pathname.endsWith("/upload")) data = {success:true, staged:!!options.staged, queueSize:options.queueSize};
      else if (parsed.pathname.endsWith("/find")) data = {success:true, count:1, files: [
        {path:"file.sk", count:1, hits: [options.hit || {line:0,col:0,len:3,text:"Foo"}]}
      ]};
      else if (/\/replace-(one|all)$/.test(parsed.pathname)) data = {success:true,count:1,staged:!!options.staged,queueSize:options.queueSize};
      else throw new Error("Unexpected request: " + url);
      return { ok: true, json: async () => data, text: async () => data };
    },
  });
  context.window = Object.assign(element(), {
    location: { pathname: "/editor/testsession", search: options.search || "", hash: options.hash || "" },
    history: { replaceState() {} },
    CastledEditorState: require("../../main/resources/panel/editor-state.js"),
  });
  vm.runInContext(source.replace(/\}\)\(\);\s*$/, `window.testEditor = {
    init: init, openFile: openFile, checkSessionStatus: checkSessionStatus,
    rememberFolderPath, getFolderJumpMatches, goToFolderFromJump, downloadName, fileKind,
    loadFileBytes, inScope, getPathFromHash, wireEdit, navigateTo, getCurrentOpenFilePath, resolveRelativePath, invalidateOpenPaths,
    upload: files => apiPostJson("/api/editor/upload", files),
    openGlobalFind, closeGlobalFind, replaceGlobalFile, replaceGlobalHit, globalFindHitRow,
    openSkriptNodes, nodeGraphToSkriptText, nodeActive: () => nodeEditorActive,
    selectNodeAt: i => { selectedNodeId = nodeGraph.nodes[i].id; },
    startNodeEdit: function(path) {
      switchToNodeEditor(path);
      structureToNodeGraph({ nodes: [{ type: "trigger", content: openFiles[path].content }] });
      selectedNodeId = nodeGraph.nodes[0].id;
    },
    editNodeLabel: applyInspectorLabel
  };\n})();`), context);
  context.window.testEditor.init();
  return {
    document, elements, requests, cm, calls, hooks: context.window.testEditor,
    closeRequests: () => closeRequests,
    close: async () => { elements["editor-close-session"].dispatch("click"); await flush(); },
    checkSession: async () => { await context.window.testEditor.checkSessionStatus(); await flush(); },
    open: async (path) => { context.window.testEditor.openFile(path); await flush(); },
    edit: (content) => cm.edit(content),
    apply: async () => { elements["editor-apply-btn"].dispatch("click"); await flush(); },
    shortcut: async (metaKey = false) => {
      document.dispatch("keydown", { key: "s", ctrlKey: !metaKey, metaKey, preventDefault() {} });
      await flush();
    },
    confirm: async (yes = true) => {
      elements[yes ? "editor-modal-confirm" : "editor-modal-cancel"].dispatch("click");
      await flush();
    },
    escape: async () => { document.dispatch("keydown", { key: "Escape", preventDefault() {} }); await flush(); },
    startNodeEdit: (path) => context.window.testEditor.startNodeEdit(path),
    editNode: (label) => {
      elements["editor-node-inspector-label"].value = label;
      context.window.testEditor.editNodeLabel();
    },
    finishSave: async () => { assert.ok(pending.length, "a save is waiting"); pending.shift()(); await flush(); },
    modalVisible: () => !elements["editor-modal"].classList.contains("hidden"),
  };
}

test("Apply changes saves edits in a previous file while viewing a clean file", async () => {
  const disk = { "A.yml": "a: old", "B.yml": "b: old" };
  const editor = createEditor(disk);
  await editor.open("A.yml");
  editor.edit("a: new");
  await editor.open("B.yml");
  await editor.apply();
  assert.deepEqual(disk, { "A.yml": "a: new", "B.yml": "b: old" });
  const refreshed = createEditor(disk);
  await refreshed.open("A.yml");
  assert.equal(refreshed.cm.getValue(), "a: new");
});

test("Ctrl+S lists all edited files before saving them together", async () => {
  const disk = { "A.yml": "a: old", "B.yml": "b: old", "C.yml": "c: old" };
  const editor = createEditor(disk);
  await editor.open("A.yml");
  editor.edit("a: new");
  await editor.open("B.yml");
  editor.edit("b: new");
  await editor.open("C.yml");
  await editor.shortcut();
  assert.equal(editor.requests.length, 0, "nothing is written before confirmation");
  assert.equal(editor.modalVisible(), true);
  assert.deepEqual(editor.elements["editor-modal-files"].children.map((child) => child.textContent), ["A.yml", "B.yml"]);
  await editor.confirm();
  assert.deepEqual(editor.requests, [[{ path: "A.yml", content: "a: new" }, { path: "B.yml", content: "b: new" }]]);
  const refreshed = createEditor(disk);
  await refreshed.open("A.yml");
  assert.equal(refreshed.cm.getValue(), "a: new");
  await refreshed.open("B.yml");
  assert.equal(refreshed.cm.getValue(), "b: new");
});

test("cancelling the multiple-file confirmation retains every edit", async () => {
  const disk = { "A.yml": "a: old", "B.yml": "b: old" };
  const editor = createEditor(disk);
  await editor.open("A.yml");
  editor.edit("a: new");
  await editor.open("B.yml");
  editor.edit("b: new");
  await editor.apply();
  await editor.shortcut();
  assert.equal(editor.modalVisible(), true, "a repeated shortcut leaves confirmation intact");
  await editor.confirm(false);
  assert.equal(editor.requests.length, 0);
  assert.match(editor.elements["editor-apply-btn"].textContent, /\(2\)/);
  await editor.open("A.yml");
  assert.equal(editor.cm.getValue(), "a: new");
  assert.equal(disk["A.yml"], "a: old");
  await editor.apply();
  assert.deepEqual(editor.elements["editor-modal-files"].children.map((child) => child.textContent), ["A.yml", "B.yml"]);
  await editor.confirm();
  assert.deepEqual(disk, { "A.yml": "a: new", "B.yml": "b: new" });
});

test("editing during a save remains unsaved after switching files", async () => {
  const disk = { "A.yml": "a: old", "B.yml": "b: old" };
  const editor = createEditor(disk, { delay: true });
  await editor.open("A.yml");
  editor.edit("a: first");
  await editor.apply();
  editor.edit("a: latest");
  await editor.open("B.yml");
  await editor.finishSave();
  assert.equal(disk["A.yml"], "a: first");
  assert.match(editor.elements["editor-apply-btn"].textContent, /\(1\)/, "newer edits still need saving");
  await editor.shortcut(true);
  await editor.finishSave();
  const refreshed = createEditor(disk);
  await refreshed.open("A.yml");
  assert.equal(refreshed.cm.getValue(), "a: latest");
});

test("repeated Ctrl+S cannot start overlapping saves", async () => {
  const editor = createEditor({ "A.yml": "a: old" }, { delay: true });
  await editor.open("A.yml");
  editor.edit("a: new");
  await editor.shortcut();
  await editor.shortcut();
  assert.equal(editor.requests.length, 1);
  await editor.finishSave();
});

test("a failed save keeps the file dirty and allows retry", async () => {
  const options = { fail: true };
  const disk = { "A.yml": "a: old" };
  const editor = createEditor(disk, options);
  await editor.open("A.yml");
  editor.edit("a: new");
  await editor.apply();
  assert.match(editor.elements["editor-apply-btn"].textContent, /\(1\)/);
  options.fail = false;
  await editor.apply();
  assert.equal(disk["A.yml"], "a: new");
  assert.equal(editor.elements["editor-apply-btn"].disabled, true);
});

test("staged changes stay visibly pending until they are applied in-game", async () => {
  const disk = { "A.yml": "a: old", "B.yml": "b: old" };
  const editor = createEditor(disk, { staged: true });
  await editor.open("A.yml");
  editor.edit("a: queued");
  await editor.open("B.yml");
  editor.edit("b: queued");
  await editor.apply();
  await editor.confirm();
  assert.deepEqual(disk, { "A.yml": "a: old", "B.yml": "b: old" });
  assert.match(editor.elements["editor-save-status"].textContent, /2 awaiting in-game approval/);
  disk["A.yml"] = "a: queued"; // Simulate /sm applyedits on the server.
  disk["B.yml"] = "b: queued";
  await editor.open("A.yml");
  await editor.open("B.yml");
  assert.equal(editor.elements["editor-save-status"].textContent, "");
});

test("a conflict in a previously edited file prevents the entire batch from saving", async () => {
  const disk = { "A.yml": "a: old", "B.yml": "b: old" };
  const editor = createEditor(disk);
  await editor.open("A.yml");
  editor.edit("a: local");
  await editor.open("B.yml");
  editor.edit("b: local");
  disk["A.yml"] = "a: external";
  await editor.apply();
  await editor.confirm();
  assert.equal(editor.requests.length, 0);
  assert.match(editor.elements["editor-toast"].textContent, /A.yml changed outside this editor/);
  assert.match(editor.elements["editor-apply-btn"].textContent, /\(2\)/);
});

test("Escape cancels multiple-file confirmation without discarding edits", async () => {
  const editor = createEditor({ "A.yml": "a: old", "B.yml": "b: old" });
  await editor.open("A.yml");
  editor.edit("a: new");
  await editor.open("B.yml");
  editor.edit("b: new");
  await editor.shortcut();
  await editor.escape();
  assert.equal(editor.modalVisible(), false);
  assert.equal(editor.requests.length, 0);
  assert.match(editor.elements["editor-apply-btn"].textContent, /\(2\)/);
});

test("node edits are included after switching to another file", async () => {
  const disk = { "A.sk": "on load:", "B.yml": "b: old" };
  const editor = createEditor(disk, { delay: true });
  await editor.open("A.sk");
  editor.startNodeEdit("A.sk");
  editor.editNode("on join:");
  await editor.apply();
  editor.editNode("on quit:");
  await editor.open("B.yml");
  await editor.finishSave();
  assert.equal(disk["A.sk"], "on join:");
  assert.match(editor.elements["editor-apply-btn"].textContent, /\(1\)/);
  await editor.shortcut();
  await editor.finishSave();
  assert.equal(disk["A.sk"], "on quit:");
});

test("server branding uses literal text and accepts only PNG data icons", async () => {
  const editor = createEditor({}, { branding: { name: "<b>Server A</b>", icon: "javascript:alert(1)" } });
  await flush();
  assert.equal(editor.elements["editor-server-name"].textContent, "<b>Server A</b>");
  assert.equal(editor.elements["editor-server-icon"].hidden, true);
});

test("close session confirms unsaved work and cancel keeps the current edits", async () => {
  const editor = createEditor({ "A.yml": "old" });
  await editor.open("A.yml");
  editor.edit("new");
  await editor.close();
  assert.equal(editor.modalVisible(), true);
  assert.equal(editor.closeRequests(), 0);
  await editor.confirm(false);
  assert.equal(editor.closeRequests(), 0);
  assert.equal(editor.cm.getValue(), "new");
  assert.match(editor.elements["editor-apply-btn"].textContent, /\(1\)/);
  await editor.close();
  await editor.confirm();
  assert.equal(editor.closeRequests(), 1);
  assert.equal(editor.elements["editor-session-closed"].classList.contains("hidden"), false);
  assert.equal(editor.elements["editor-workspace"].classList.contains("hidden"), true);
  await editor.shortcut();
  assert.equal(editor.requests.length, 0, "closed sessions cannot apply edits");
});

test("closure by an in-game command is picked up by session status", async () => {
  const options = {};
  const editor = createEditor({ "A.yml": "old" }, options);
  await editor.open("A.yml");
  options.closed = true;
  await editor.checkSession();
  assert.equal(editor.elements["editor-session-closed"].classList.contains("hidden"), false);
  assert.equal(editor.elements["editor-workspace"].classList.contains("hidden"), true);
});

test("all API requests use same-origin cookies and the path session, ignoring foreign URL parameters", async () => {
  const editor = createEditor({"file.yml":"hello"}, {search:"?server=example.net&token=bad"});
  await flush();
  await editor.open("file.yml");
  editor.edit("updated");
  await editor.apply();
  await editor.hooks.upload({dir:"", files:[]});
  await editor.hooks.loadFileBytes("pack/encoded?#.png",true);
  await editor.close();
  assert.ok(editor.calls.some(call => call.url.pathname.endsWith("/file-bytes")));
  assert.ok(editor.calls.some(call => call.url.pathname.endsWith("/session/close")));
  for (const call of editor.calls) {
    assert.equal(call.url.origin,"http://editor.test");
    assert.equal(call.url.searchParams.has("token"),false);
    assert.equal(call.mode,"same-origin");
    assert.equal(call.credentials,"same-origin");
    assert.equal(call.redirect,"error");
    assert.equal(call.cache,"no-store");
    assert.equal(call.headers["X-ServerManager-Session"],"testsession");
    assert.equal(call.headers["X-ServerManager"],"1");
    if (call.method === "POST") assert.equal(call.headers["Content-Type"],"application/json");
  }
});

test("scoped sessions stay under the allowed base path and preserve escaped folder names", async () => {
  const basePath = "Skript/scripts";
  const bad = createEditor({}, {basePath, hash:"#/files/Skript/scripts/%2E%2E/private"});
  await flush();
  assert.equal(bad.hooks.getPathFromHash(),basePath);
  bad.hooks.navigateTo("");
  bad.hooks.navigateTo("Skript/scripts-other");
  assert.ok(bad.calls.filter(call => call.url.pathname.endsWith("/files"))
    .every(call => call.url.searchParams.get("path")===basePath));
  const good = createEditor({}, {basePath,hash:"#/files/Skript/scripts/events%20%23%201"});
  await flush();
  assert.equal(good.hooks.getPathFromHash(),"Skript/scripts/events # 1");
  assert.equal(good.hooks.inScope("Skript/scripts/ok.sk"),true);
  assert.equal(good.hooks.inScope("Skript/scripts-other/other.sk"),false);
});

test("saving a file passes the preflight revision, including PNG writes", async () => {
  const revision = "a".repeat(64);
  const editor = createEditor({"file.yml":"hello"}, {revision});
  await editor.open("file.yml");
  editor.edit("updated");
  await editor.apply();
  assert.deepEqual(editor.requests[0],[{path:"file.yml",content:"updated",expectedRevision:revision}]);
  const byteState = await editor.hooks.loadFileBytes("pack.png",true);
  assert.equal(byteState.revision,revision);
  const png = editor.hooks.wireEdit({path:"pack.png",kind:"image",expectedRevision:revision,data:"AQID"});
  assert.deepEqual({...png},{path:"pack.png",data:"AQID",encoding:"base64",expectedRevision:revision});
});

test("a partial batch keeps only the failed edit for retry", async () => {
  const editor = createEditor({"A.yml":"first","B.yml":"second"},{partial:true});
  await editor.open("A.yml");
  editor.edit("updated one");
  await editor.open("B.yml");
  editor.edit("updated two");
  await editor.apply();
  await editor.confirm();
  assert.equal(editor.elements["editor-save-status"].textContent,"1 unsaved file");
  await editor.apply();
  assert.deepEqual(editor.requests[1],[{path:"B.yml",content:"updated two"}]);
});

test("file operations keep newer local drafts and cannot move above the session root", async () => {
  const editor = createEditor({"Skript/scripts/A.sk":"on load:"},{basePath:"Skript/scripts"});
  await editor.open("Skript/scripts/A.sk");
  editor.edit("on join:");
  editor.hooks.invalidateOpenPaths(["Skript/scripts"]);
  assert.equal(editor.elements["editor-save-status"].textContent,"1 unsaved file");
  assert.equal(editor.hooks.resolveRelativePath("Skript/scripts","../config.yml"),null);
  assert.equal(editor.hooks.resolveRelativePath("Skript/scripts/a","../B.sk"),"Skript/scripts/B.sk");
  await editor.apply();
  assert.deepEqual(editor.requests[0],[{path:"Skript/scripts/A.sk",content:"on join:"}]);
});

test("deep scopes list their root once and resolve folder jumps relative to that root", async () => {
  const basePath = "Skript/scripts/world";
  const editor = createEditor({}, {basePath});
  await flush();
  editor.hooks.rememberFolderPath(basePath + "/custom");
  editor.hooks.rememberFolderPath("outside");
  assert.deepEqual(Array.from(editor.hooks.getFolderJumpMatches("")),[basePath,basePath+"/custom"]);
  editor.hooks.goToFolderFromJump("custom/season");
  await flush();
  const last = editor.calls.filter(call => call.url.pathname.endsWith("/files")).at(-1);
  assert.equal(last.url.searchParams.get("path"),basePath+"/custom/season");
});

test("a single directory downloads as a TAR.GZ and names use the server's UTF-8 filename", async () => {
  const editor = createEditor({});
  await flush();
  const {downloadName, fileKind} = editor.hooks;
  assert.equal(downloadName("attachment; filename*=UTF-8''archive.tar.gz", ["world"]), "archive.tar.gz");
  assert.equal(downloadName("attachment; filename*=UTF-8''%C3%A9%20%23%201.yml", ["file"]), "é # 1.yml");
  assert.equal(downloadName('attachment; filename="original.yml"', ["file"]), "original.yml");
  assert.equal(downloadName("", ["Project/100%.txt"]), "100%.txt");
  assert.equal(fileKind("icons.RAR", false)[0], "archive");
  assert.equal(fileKind("backup.zip", true)[0], "folder");
});

test("folder jump indexes unvisited folders once on focus and navigates without leaking outside the session", async () => {
  const basePath = "Project";
  const nested = basePath + "/config/season #1/events";
  const editor = createEditor({}, {basePath, folders: () => ({folders:[nested, "ProjectBackup/events"]})});
  await flush();
  const indexes = () => editor.calls.filter(c => c.url.pathname === "/api/editor/folders").length;
  assert.equal(indexes(), 0);
  const input = editor.document.activeElement = editor.elements["editor-folder-jump-input"];
  input.dispatch("focus");
  input.value = "events";
  input.dispatch("input");
  input.dispatch("focus");
  await flush();
  assert.deepEqual(Array.from(editor.hooks.getFolderJumpMatches(input.value)), [nested]);
  input.dispatch("keydown", { key:"Enter", preventDefault() {} });
  await flush();
  assert.equal(editor.calls.at(-1).url.searchParams.get("path"), nested);
  input.dispatch("focus");
  await flush();
  assert.equal(indexes(), 1);
  editor.elements["file-refresh"].dispatch("click");
  input.dispatch("focus");
  await flush();
  assert.equal(indexes(), 2);
});

test("folder jump keeps visited paths on a partial scan or a transient failure", async () => {
  const options = {folders: () => { throw new Error("offline"); }};
  const editor = createEditor({}, options);
  await flush();
  const input = editor.elements["editor-folder-jump-input"];
  editor.hooks.rememberFolderPath("other/events");
  input.dispatch("focus");
  await flush();
  assert.deepEqual(Array.from(editor.hooks.getFolderJumpMatches("events")), ["other/events"]);
  options.folders = () => ({folders:["plugins/events"], truncated:true});
  input.dispatch("focus");
  await flush();
  assert.deepEqual(Array.from(editor.hooks.getFolderJumpMatches("events")), ["other/events","plugins/events"]);
});

test("an initial file opens in its containing folder", async () => {
  const basePath = "Skript/scripts";
  const openPath = basePath + "/season/active.sk";
  const editor = createEditor({[openPath]:"on load:"}, {basePath,openPath});
  await flush();
  const listing = editor.calls.find(call => call.url.pathname.endsWith("/files"));
  assert.equal(listing.url.searchParams.get("path"),basePath+"/season");
  assert.equal(editor.hooks.getCurrentOpenFilePath(),openPath);
});

test("a queued upload immediately warns before closing and the next poll reconciles approval", async () => {
  const options = {staged:true};
  const editor = createEditor({},options);
  await flush();
  await editor.hooks.upload({dir:"",files:[{name:"test.yml",data:"aGk="}]});
  assert.match(editor.elements["editor-save-status"].textContent,/1 awaiting/);
  await editor.close();
  assert.equal(editor.closeRequests(),0);
  assert.match(editor.elements["editor-modal-message"].textContent,/1 queued/);
  await editor.confirm(false);
  options.staged = false;
  await editor.checkSession();
  assert.equal(editor.elements["editor-save-status"].textContent,"");
  assert.equal(editor.elements["editor-trust-banner"].classList.contains("hidden"),true);
  await editor.close();
  assert.equal(editor.closeRequests(),1);
});

test("directory replace-one highlights the long-line preview and submits absolute offsets and original case", async () => {
  const hit = {line:7,col:411,len:3,text:"aa FoO bb",previewStart:408};
  const editor = createEditor({}, {staged:true, hit});
  await flush();
  editor.elements["editor-global-find-input"].value = "foo";
  editor.elements["editor-global-replace-input"].value = "bar";
  editor.hooks.openGlobalFind();
  await flush();
  const row = editor.hooks.globalFindHitRow("file.sk",hit);
  assert.match(row.children[0].innerHTML,/aa <mark[^>]*>FoO<\/mark> bb/);
  row.children[1].dispatch("click");
  await flush();
  const request = editor.calls.find(call => call.url.pathname.endsWith("/replace-one"));
  assert.deepEqual(JSON.parse(request.body),{path:"file.sk",line:7,start:411,end:414,expect:"FoO",replaceWith:"bar"});
  assert.match(editor.elements["editor-toast"].textContent,/queued for approval/);
  assert.match(editor.elements["editor-save-status"].textContent,/1 awaiting/);
});

test("directory replacement keeps the case toggle on reopen and distinguishes queued from applied", async () => {
  const editor = createEditor({}, {staged:true,queueSize:1});
  await flush();
  editor.elements["editor-global-find-input"].value = "Foo";
  editor.hooks.openGlobalFind();
  await flush();
  editor.hooks.replaceGlobalFile("file.sk");
  await flush();
  assert.match(editor.elements["editor-toast"].textContent,/Queued 1 replacement/);
  editor.elements["editor-global-find-case"].dispatch("click");
  await flush();
  editor.hooks.closeGlobalFind();
  editor.hooks.openGlobalFind();
  await flush();
  editor.elements["editor-global-replace-all"].dispatch("click");
  await editor.confirm();
  const flags = editor.calls.filter(call => call.url.pathname.endsWith("/replace-all")).map(call => JSON.parse(call.body).caseSensitive);
  assert.deepEqual(flags,[false,true]);
  assert.match(editor.elements["editor-save-status"].textContent,/1 awaiting/);
  assert.match(editor.elements["editor-toast"].textContent,/1 file\(s\) queued/);
});

test("nodes preserve comments, sibling effects, command triggers, indentation and line endings", async () => {
  const source = ["# keep","on join:","  send \"hello\"","  send \"world\"","","command /hi:",
    "  description: Hi","  trigger:","    send \"hi\"","", "# end", ""].join("\r\n");
  const disk = {"A.sk":source};
  const editor = createEditor(disk);
  await editor.open("A.sk");
  editor.hooks.openSkriptNodes("A.sk");
  assert.equal(editor.hooks.nodeActive(),true);
  assert.equal(editor.hooks.nodeGraphToSkriptText(),source);
  editor.hooks.selectNodeAt(2);
  editor.editNode('send "friend"');
  await editor.apply();
  assert.equal(disk["A.sk"],source.replace("world","friend"));
});

test("unrepresentable scripts remain in the text editor with local work intact", async () => {
  const editor = createEditor({"A.sk":"on load:"});
  await editor.open("A.sk");
  const mixed = "on load:\r\n  send \"one\"\n  send \"two\"";
  editor.edit(mixed);
  editor.hooks.openSkriptNodes("A.sk");
  assert.equal(editor.hooks.nodeActive(),false);
  assert.match(editor.elements["editor-toast"].textContent,/text editor/);
  assert.equal(editor.cm.getValue(),mixed);
  assert.equal(editor.requests.length,0);
});
