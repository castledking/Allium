// Node fetch and fake DOMs don't apply a document's referrer policy to Origin.
const assert = require("node:assert/strict");
const { spawn, spawnSync } = require("node:child_process");
const fs = require("node:fs");
const http = require("node:http");
const os = require("node:os");
const path = require("node:path");
const { test } = require("node:test");
const { once } = require("node:events");

const assets = path.join(__dirname, "../../main/resources/panel");

for (const [engine, binary] of [["firefox", process.env.FIREFOX], ["chromium", process.env.CHROMIUM]]) {
  const available = binary || spawnSync(engine, ["--version"]).status === 0;
  test(engine + ": Apply sends the panel origin without disclosing the session URL", {
    skip: !available && "set " + engine.toUpperCase() + " to run this test"
  }, t => checkBrowser(t, engine, binary || engine));
}

async function checkBrowser(t, engine, browser) {
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), "panel-origin-"));
  const calls = [];
  let applied;
  const posted = new Promise(resolve => { applied = resolve; });
  const server = http.createServer((req, res) => {
    const url = req.url.split("?")[0];
    const send = (type, body) => {
      res.setHeader("Content-Type", type);
      res.setHeader("Referrer-Policy", "no-referrer");
      res.end(body);
    };
    const json = data => send("application/json", JSON.stringify(data));
    const asset = file => fs.readFileSync(path.join(assets, file), "utf8");
    if (url === "/") return send("text/html", asset("login.html"));
    if (url === "/api/login") {
      calls.push({ headers: req.headers });
      return json({ path: "/editor/0123456789abcdef" });
    }
    if (url === "/editor/0123456789abcdef") {
      return send("text/html", asset("index.html").replace("</head>", '<script defer src="/edit.js"></script></head>'));
    }
    if (url === "/edit.js") return send("text/javascript", [
      "const timer = setInterval(() => {",
      "  const editor = document.getElementById('editor-content').CodeMirror;",
      "  if (!editor || editor.getValue() !== 'before') return;",
      "  clearInterval(timer);",
      "  editor.replaceRange('after', {line:0,ch:0}, {line:0,ch:6}, '+input');",
      "  document.getElementById('editor-apply-btn').click();",
      "}, 20);"
    ].join("\n"));
    if (/^\/editor\/[a-z-]+\.(js|css)$/.test(url)) {
      return send(url.endsWith(".js") ? "text/javascript" : "text/css", asset(url.slice(8)));
    }
    if (url === "/api/editor/session") return json({ valid: true, basePath: "", openPath: "demo.txt" });
    if (url === "/api/editor/files") return json({ folders: [], files: ["demo.txt"] });
    if (url === "/api/editor/file-state") return json({ exists: true, content: "before", revision: "v1" });
    if (url === "/api/editor/file") return send("text/plain", "before");
    if (url === "/api/editor/apply") {
      let body = "";
      req.on("data", chunk => { body += chunk; });
      return req.on("end", () => {
        calls.push({ headers: req.headers, body });
        applied();
        json({ success: true, staged: true, queueSize: 1 });
      });
    }
    res.writeHead(404).end();
  });
  t.after(() => {
    server.close();
    fs.rmSync(profile, { recursive: true, force: true, maxRetries: 3 });
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const origin = "http://127.0.0.1:" + server.address().port;
  const args = engine === "firefox" ? ["--headless", "--no-remote", "--profile", profile] : [
    "--headless", "--disable-background-networking", "--disable-extensions", "--disable-sync",
    "--no-first-run", "--user-data-dir=" + profile
  ];
  const child = spawn(browser, [...args, origin + "/#test-login"], { stdio: "ignore" });
  const exit = once(child, "exit");
  const timeout = setTimeout(() => child.kill("SIGKILL"), 20000);
  try {
    await Promise.race([posted, exit]);
  } finally {
    if (child.exitCode === null && !child.signalCode) child.kill();
    await exit;
    clearTimeout(timeout);
  }
  assert.equal(calls.length, 2);
  assert.equal(JSON.parse(calls[1].body).edits[0].content, "after");
  for (const { headers } of calls) {
    assert.equal(headers.origin, origin);
    assert.equal(headers["sec-fetch-site"], "same-origin");
    assert.ok(!headers.referer || headers.referer === origin + "/");
  }
}
