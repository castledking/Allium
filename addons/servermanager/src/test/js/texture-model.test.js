const assert = require("node:assert/strict");
const test = require("node:test");
const { TextureDocument, parseHex, toHex, collectColors, constrainLine, stripFrames, hsvToRgb, rgbToHsv } = require("../../main/resources/panel/texture-model.js");

const RED = [255, 0, 0, 255];
const BLUE = [0, 0, 255, 255];

function pixel(doc, x, y, layer = doc.activeIndex) {
  return doc.layerPixel(layer, x, y);
}

function paint(doc, points, color = RED, extra = {}) {
  doc.beginChange("Pencil");
  points.forEach(([x, y]) => doc.stamp(x, y, { color, size: 1, ...extra }));
  return doc.endChange();
}

test("a stroke is one undo step and undo/redo restore the exact pixels", () => {
  const doc = new TextureDocument(4, 4);
  paint(doc, [[0, 0], [1, 0], [2, 0]]);
  assert.deepEqual(pixel(doc, 1, 0), RED);
  assert.equal(doc.undoStack.length, 1);

  doc.undo();
  assert.deepEqual(pixel(doc, 1, 0), [0, 0, 0, 0]);
  doc.redo();
  assert.deepEqual(pixel(doc, 2, 0), RED);
});

test("state ids identify saved content across undo and redo", () => {
  const doc = new TextureDocument(2, 2);
  const saved = doc.stateId;
  paint(doc, [[0, 0]]);
  assert.notEqual(doc.stateId, saved, "an edit moves away from the saved state");
  doc.undo();
  assert.equal(doc.stateId, saved, "undoing back to the saved pixels is clean again");
  doc.redo();
  const afterRedo = doc.stateId;
  doc.undo();
  paint(doc, [[1, 1]], BLUE);
  assert.notEqual(doc.stateId, afterRedo, "a new branch never reuses an old id");
  assert.notEqual(doc.stateId, saved);
});

test("painting over a pixel with its own colour records nothing", () => {
  const doc = new TextureDocument(2, 2, new Uint8ClampedArray(16).fill(255));
  const entry = paint(doc, [[0, 0]], [255, 255, 255, 255]);
  assert.equal(entry, null);
  assert.equal(doc.undoStack.length, 0);
  assert.equal(doc.stateId, 0);
});

test("a stroke that ends where it began records nothing", () => {
  const doc = new TextureDocument(2, 2);
  doc.beginChange("Pencil");
  doc.setPixel(0, 0, 1, 2, 3, 255);
  doc.setPixel(0, 0, 0, 0, 0, 0);
  assert.equal(doc.endChange(), null);
  assert.equal(doc.undoStack.length, 0);
});

test("cancelling a change restores the layer without history", () => {
  const doc = new TextureDocument(3, 3);
  doc.beginChange("Adjust");
  doc.stamp(1, 1, { color: RED, size: 3 });
  doc.cancelChange();
  for (let y = 0; y < 3; y++) for (let x = 0; x < 3; x++) assert.deepEqual(pixel(doc, x, y), [0, 0, 0, 0]);
  assert.equal(doc.undoStack.length, 0);
});

test("brush size and mirroring follow the mod's square footprint", () => {
  const doc = new TextureDocument(6, 6);
  doc.beginChange("Pencil");
  doc.stamp(1, 1, { color: RED, size: 2, mirror: { x: true, y: false } });
  doc.endChange();
  // size 2 at (1,1) covers x 0..1, y 0..1; mirrored across x covers x 4..5.
  for (const [x, y] of [[0, 0], [1, 0], [0, 1], [1, 1], [4, 0], [5, 0], [4, 1], [5, 1]]) {
    assert.deepEqual(pixel(doc, x, y), RED, `pixel ${x},${y}`);
  }
  assert.deepEqual(pixel(doc, 2, 0), [0, 0, 0, 0]);
});

test("the noise brush varies each pixel once per stroke", () => {
  const doc = new TextureDocument(1, 1);
  let calls = 0;
  const random = () => (calls++ === 0 ? 1 : 0);  // first call brightens, later ones darken
  doc.beginChange("Brush");
  doc.stamp(0, 0, { color: [100, 100, 100, 255], size: 1, variation: 0.5, random });
  doc.stamp(0, 0, { color: [100, 100, 100, 255], size: 1, variation: 0.5, random });
  doc.endChange();
  assert.deepEqual(pixel(doc, 0, 0), [150, 150, 150, 255]);
  assert.equal(calls, 1);
});

test("contiguous fill stays inside its region; global fill replaces the colour everywhere", () => {
  // Two red areas separated by a blue column.
  const doc = new TextureDocument(3, 2);
  doc.beginChange("Setup");
  for (let y = 0; y < 2; y++) {
    doc.setPixel(0, y, ...RED);
    doc.setPixel(1, y, ...BLUE);
    doc.setPixel(2, y, ...RED);
  }
  doc.endChange();

  doc.beginChange("Fill");
  assert.equal(doc.fill(0, 0, [0, 255, 0, 255], true), 2);
  doc.endChange();
  assert.deepEqual(pixel(doc, 2, 0), RED);

  doc.undo();
  doc.beginChange("Fill");
  assert.equal(doc.fill(0, 0, [0, 255, 0, 255], false), 4);
  doc.endChange();
  assert.deepEqual(pixel(doc, 2, 1), [0, 255, 0, 255]);
});

test("filling transparency treats every fully transparent pixel alike", () => {
  const doc = new TextureDocument(2, 1);
  doc.beginChange("Setup");
  doc.setPixel(1, 0, 9, 9, 9, 0);  // transparent, but with stray RGB
  doc.endChange();
  doc.beginChange("Fill");
  assert.equal(doc.fill(0, 0, RED, true), 2);
  doc.endChange();
  assert.deepEqual(pixel(doc, 1, 0), RED);
});

test("lines connect their end points and Shift-constraint snaps to 45°", () => {
  const doc = new TextureDocument(5, 5);
  doc.beginChange("Line");
  doc.strokeLine(0, 0, 4, 4, { color: RED, size: 1 });
  doc.endChange();
  for (let i = 0; i < 5; i++) assert.deepEqual(pixel(doc, i, i), RED);
  assert.deepEqual(constrainLine(0, 0, 9, 1), [9, 0]);
  assert.deepEqual(constrainLine(0, 0, 1, 9), [0, 9]);
  assert.deepEqual(constrainLine(0, 0, 4, -5), [5, -5]);
});

test("rectangles outline by brush size or fill completely", () => {
  const doc = new TextureDocument(5, 5);
  doc.beginChange("Rectangle");
  doc.rect(0, 0, 4, 4, { color: RED, size: 1 }, false);
  doc.endChange();
  assert.deepEqual(pixel(doc, 0, 2), RED);
  assert.deepEqual(pixel(doc, 2, 2), [0, 0, 0, 0]);
  doc.beginChange("Rectangle");
  doc.rect(4, 4, 0, 0, { color: BLUE, size: 1 }, true);
  doc.endChange();
  assert.deepEqual(pixel(doc, 2, 2), BLUE);
});

test("layers composite with straight alpha and opacity", () => {
  const doc = new TextureDocument(1, 1, new Uint8ClampedArray([0, 0, 255, 255]));
  doc.addLayer();
  doc.beginChange("Pencil");
  doc.setPixel(0, 0, 255, 0, 0, 128);
  doc.endChange();
  const blended = doc.compositePixel(0, 0);
  assert.deepEqual(blended, [128, 0, 127, 255]);
  doc.setLayerProps(1, { visible: false });
  assert.deepEqual(doc.compositePixel(0, 0), [0, 0, 255, 255]);
  doc.undo();
  assert.deepEqual(doc.compositePixel(0, 0), [128, 0, 127, 255]);
});

test("a single layer composites to its exact pixels, including faint alpha", () => {
  const rgba = new Uint8ClampedArray([10, 20, 30, 1, 200, 100, 50, 254]);
  const doc = new TextureDocument(2, 1, rgba);
  assert.deepEqual(Array.from(doc.composite()), Array.from(rgba));
});

test("merging down bakes the upper layer into the lower one", () => {
  const doc = new TextureDocument(1, 1, new Uint8ClampedArray([0, 0, 255, 255]));
  doc.addLayer();
  doc.beginChange("Pencil");
  doc.setPixel(0, 0, 255, 0, 0, 255);
  doc.endChange();
  doc.mergeDown(1);
  assert.equal(doc.layers.length, 1);
  assert.deepEqual(pixel(doc, 0, 0, 0), RED);
  doc.undo();
  assert.equal(doc.layers.length, 2);
});

test("layer reorder, duplicate and delete are undoable", () => {
  const doc = new TextureDocument(1, 1);
  doc.addLayer();
  doc.duplicateLayer(1);
  assert.equal(doc.layers.length, 3);
  doc.moveLayer(2, -1);
  assert.equal(doc.activeIndex, 1);
  doc.removeLayer(0);
  assert.equal(doc.layers.length, 2);
  doc.undo();
  doc.undo();
  doc.undo();
  doc.undo();
  assert.equal(doc.layers.length, 1);
  assert.equal(doc.stateId, 0);
});

test("renaming a layer is not unsaved work", () => {
  const doc = new TextureDocument(1, 1);
  doc.renameLayer(0, "Shading");
  assert.equal(doc.layers[0].name, "Shading");
  assert.equal(doc.stateId, 0);
});

test("transforms move pixels and are undoable", () => {
  // 3x2 image with distinct values in the red channel.
  const rgba = new Uint8ClampedArray(3 * 2 * 4);
  for (let i = 0; i < 6; i++) rgba.set([i + 1, 0, 0, 255], i * 4);
  const doc = new TextureDocument(3, 2, rgba);
  const red = () => Array.from({ length: doc.width * doc.height }, (_, i) => doc.layers[0].data[i * 4]);

  doc.flipHorizontal();
  assert.deepEqual(red(), [3, 2, 1, 6, 5, 4]);
  doc.undo();
  doc.flipVertical();
  assert.deepEqual(red(), [4, 5, 6, 1, 2, 3]);
  doc.undo();

  doc.rotate(true);
  assert.equal(doc.width, 2);
  assert.equal(doc.height, 3);
  assert.deepEqual(red(), [4, 1, 5, 2, 6, 3]);
  doc.undo();
  doc.rotate(false);
  assert.deepEqual(red(), [3, 6, 2, 5, 1, 4]);
  doc.undo();
  assert.equal(doc.width, 3);

  doc.offset(1, 0);
  assert.deepEqual(red(), [3, 1, 2, 6, 4, 5]);
  doc.undo();
  assert.deepEqual(red(), [1, 2, 3, 4, 5, 6]);
});

test("resizing the canvas anchors existing pixels and scaling uses nearest neighbour", () => {
  const doc = new TextureDocument(2, 2, new Uint8ClampedArray(16).fill(255));
  doc.resizeCanvas(4, 4, 0, 0);
  assert.equal(doc.width, 4);
  assert.deepEqual(pixel(doc, 1, 1), [255, 255, 255, 255]);
  assert.deepEqual(pixel(doc, 2, 2), [0, 0, 0, 0]);
  doc.undo();
  doc.scaleImage(4, 4);
  assert.deepEqual(pixel(doc, 3, 3), [255, 255, 255, 255]);
});

test("moving a selection carries pixels without erasing what transparent areas cover", () => {
  const doc = new TextureDocument(3, 1);
  doc.beginChange("Setup");
  doc.setPixel(0, 0, ...RED);
  doc.setPixel(2, 0, ...BLUE);
  doc.endChange();
  const block = doc.readRegion(0, 0, 0, 2, 1);  // red + transparent
  doc.beginChange("Move");
  doc.clearRegion(0, 0, 2, 1);
  doc.writeRegion(1, 0, 2, 1, block);
  doc.endChange();
  assert.deepEqual(pixel(doc, 0, 0), [0, 0, 0, 0]);
  assert.deepEqual(pixel(doc, 1, 0), RED);
  assert.deepEqual(pixel(doc, 2, 0), BLUE, "the transparent half of the block did not erase blue");
});

test("hue shifts keep alpha and leave transparent pixels alone", () => {
  const doc = new TextureDocument(2, 1, new Uint8ClampedArray([255, 0, 0, 200, 7, 7, 7, 0]));
  doc.beginChange("Adjust colours");
  doc.adjustColors({ hue: 120 });
  doc.endChange();
  assert.deepEqual(pixel(doc, 0, 0), [0, 255, 0, 200]);
  assert.deepEqual(pixel(doc, 1, 0), [7, 7, 7, 0]);
});

test("history is capped without losing track of the bottom state", () => {
  const doc = new TextureDocument(1, 1);
  for (let i = 0; i < 205; i++) paint(doc, [[0, 0]], [i, 0, 0, 255]);
  assert.equal(doc.undoStack.length, 200);
  while (doc.undo()) {}
  assert.notEqual(doc.stateId, 0, "the original state is no longer reachable");
  assert.deepEqual(pixel(doc, 0, 0), [4, 0, 0, 255]);
});

test("colour helpers parse and format hex and convert HSV", () => {
  assert.deepEqual(parseHex("#f00"), [255, 0, 0, 255]);
  assert.deepEqual(parseHex("00ff0080"), [0, 255, 0, 128]);
  assert.equal(parseHex("#12345"), null);
  assert.equal(parseHex("zzz"), null);
  assert.equal(toHex([255, 128, 0, 255]), "#ff8000");
  assert.equal(toHex([255, 128, 0, 10]), "#ff80000a");
  for (const rgb of [[255, 0, 0], [12, 200, 77], [0, 0, 0], [255, 255, 255], [128, 128, 64]]) {
    const hsv = rgbToHsv(...rgb);
    assert.deepEqual(hsvToRgb(...hsv), rgb);
  }
});

test("palette extraction orders colours by use and skips transparency", () => {
  const rgba = new Uint8ClampedArray([
    1, 1, 1, 255,
    2, 2, 2, 255,
    2, 2, 2, 255,
    9, 9, 9, 0,
  ]);
  assert.deepEqual(collectColors(rgba, 10), [[2, 2, 2, 255], [1, 1, 1, 255]]);
});

test("animation strips are recognised from their shape", () => {
  assert.equal(stripFrames(16, 16), 1);
  assert.equal(stripFrames(16, 64), 4);
  assert.equal(stripFrames(16, 40), 1);
  assert.equal(stripFrames(16, 64, 32), 2);
});
