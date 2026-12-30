const assert = require("node:assert/strict");
const test = require("node:test");
const { recordChange, hasExternalChange, outdentWidth, buildLooseFindPattern } = require("../../main/resources/panel/editor-state.js");

test("edits belong to the currently displayed file, not the first opened file", () => {
  const openFiles = {
    "plugins/A/config.yml": { content: "a: old", dirty: false },
    "plugins/B/config.yml": { content: "b: old", dirty: false },
  };
  const modified = new Set();

  recordChange(openFiles, modified, "plugins/B/config.yml", "b: new", "+input");

  assert.deepEqual(openFiles["plugins/A/config.yml"], { content: "a: old", dirty: false });
  assert.deepEqual(openFiles["plugins/B/config.yml"], { content: "b: new", dirty: true });
  assert.deepEqual([...modified], ["plugins/B/config.yml"]);
});

test("switching files with setValue does not create a phantom edit", () => {
  const openFiles = { "plugins/B/config.yml": { content: "b: old", dirty: false } };
  const modified = new Set();

  const recorded = recordChange(openFiles, modified, "plugins/B/config.yml", "b: old", "setValue");

  assert.equal(recorded, false);
  assert.equal(openFiles["plugins/B/config.yml"].dirty, false);
  assert.equal(modified.size, 0);
});

test("external changes are detected against the content originally loaded", () => {
  assert.equal(hasExternalChange("before", { exists: true, content: "before" }), false);
  assert.equal(hasExternalChange("before", { exists: true, content: "after" }), true);
  assert.equal(hasExternalChange("before", { exists: false, content: null }), true);
  assert.equal(hasExternalChange(null, { exists: true, content: "created elsewhere" }), true);
});

test("relative outdent preserves nested YAML structure", () => {
  const before = [
    "      Item_39:",
    "        Amount: 1",
    "        Buy:",
    "          Price: 0.0",
    "          Commands:",
    "            - '[OPEN_SHOP] shop'",
  ];

  const after = before.map((line) => line.slice(outdentWidth(line, 2)));

  assert.deepEqual(after, [
    "    Item_39:",
    "      Amount: 1",
    "      Buy:",
    "        Price: 0.0",
    "        Commands:",
    "          - '[OPEN_SHOP] shop'",
  ]);
});

// A scoreboard header as TAB writes it: one YAML scalar folded across two lines,
// so the logical message holds a space where the file holds a newline plus indent.
const FOLDED_HEADER = [
  "- '   <gradient:#B5B5B5:#B5B5B5><shadow:#000000:1>%localtime_time_dd MMM,",
  "  yyyy%</shadow></gradient> &#777777v0.2.9'",
].join("\n");

const HEADER_QUERY =
  "- '   <gradient:#B5B5B5:#B5B5B5><shadow:#000000:1>%localtime_time_dd MMM,         yyyy%</shadow></gradient> &#777777v0.2.9'";

test("a message copied out of a folded YAML scalar still finds its line", () => {
  assert.equal(FOLDED_HEADER.indexOf(HEADER_QUERY), -1);

  const matches = FOLDED_HEADER.match(buildLooseFindPattern(HEADER_QUERY, false));

  assert.equal(matches.length, 1);
  assert.equal(matches[0], FOLDED_HEADER);
});

test("every folded copy of the message is found, not just the first", () => {
  const document = [FOLDED_HEADER, "", FOLDED_HEADER, FOLDED_HEADER].join("\n");

  assert.equal(document.match(buildLooseFindPattern(HEADER_QUERY, false)).length, 3);
});

test("a whitespace-tolerant query still requires whitespace to be present", () => {
  const pattern = buildLooseFindPattern("Rank:  &fMoney", false);

  assert.equal("      - '<shadow:#000000:1>Rank:  &fMoney: $10'".match(pattern).length, 1);
  assert.equal("      - '<shadow:#000000:1>Rank:&fMoney: $10'".match(pattern), null);
});

test("regex metacharacters in a query stay literal", () => {
  const pattern = buildLooseFindPattern("Price: $10.00 (usd)", false);

  assert.equal("Price: $10.00 (usd)".match(pattern).length, 1);
  assert.equal("Price: $10999 (usd)".match(pattern), null);
});

test("case sensitivity is carried over from the literal search", () => {
  assert.equal("prefix: <gradient:#aaa>".match(buildLooseFindPattern("prefix: <GRADIENT:#aaa>", true)), null);
  assert.equal("prefix: <gradient:#aaa>".match(buildLooseFindPattern("prefix: <GRADIENT:#aaa>", false)).length, 1);
});

test("non-breaking spaces are treated as whitespace too", () => {
  const pattern = buildLooseFindPattern("Rank:  Money", false);

  assert.equal("Rank:  Money".match(pattern).length, 1);
  assert.equal("Rank:\u00a0\u00a0Money".match(pattern).length, 1);
});

test("a query without whitespace needs no tolerant pattern", () => {
  assert.equal(buildLooseFindPattern("<gradient:", false), null);
  assert.equal(buildLooseFindPattern("", false), null);
});

test("long whitespace runs stay fast", () => {
  const pattern = buildLooseFindPattern(" ".repeat(3) + "zzz", false);
  const started = Date.now();

  assert.equal(" ".repeat(200000).match(pattern), null);
  assert.ok(Date.now() - started < 1000);
});
