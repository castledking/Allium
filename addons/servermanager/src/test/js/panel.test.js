const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const test = require("node:test");
const vm = require("node:vm");
const base = path.join(__dirname,"../../main/resources/panel");
const source = file => fs.readFileSync(path.join(base,file),"utf8");
const html = source("index.html");

test("every panel resource is packaged under /editor/ and executable without inline handlers", () => {
  const scripts = [...html.matchAll(/<script[^>]*src="([^"]+)"[^>]*><\/script>/g)];
  assert.equal(scripts.length, (html.match(/<script/g)||[]).length);
  assert.equal(scripts.at(-1)[1],"/editor/editor.js");
  assert.doesNotMatch(html,/\bon\w+\s*=|https?:\/\/|javascript:|\/demo\/|\/asm\b/i);
  for (const [,url] of html.matchAll(/(?:src|href)="([^"]+)"/g)) {
    if (url.startsWith("#")) { assert.ok(html.includes('id="'+url.slice(1)+'"')); continue; }
    assert.match(url,/^\/editor\/[a-z-]+\.(css|js)$/);
    const asset = source(url.slice(8));
    if (url.endsWith(".js")) new vm.Script(asset);
    else assert.doesNotMatch(asset, /@import|url\s*\(\s*["']?https?:/);
  }
  assert.match(source("codemirror.js"),/MIT License/);
  assert.match(source("codemirror.css"),/MIT License/);
});

test("all referenced editor and console controls exist exactly once", () => {
  const ids = [...html.matchAll(/\bid="([^"]+)"/g)].map(m=>m[1]);
  const unique = new Set(ids);
  assert.equal(unique.size,ids.length);
  for (const [file,prefix] of [["editor.js",""],["console.js","console-"]]) {
    for (const [,id] of source(file).matchAll(/\bel\("([^"]+)"\)/g)) {
      assert.ok(unique.has(prefix+id),file+" missing "+prefix+id);
    }
  }
});
