(function (root, factory) {
  var api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  root.CastledTexture = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict";

  /**
   * Pixel document behind the texture editor: straight-alpha RGBA layers, the drawing
   * operations, and an undo history. Kept free of the DOM so it can be tested in Node.
   *
   * Every history entry carries a unique id and `stateId` is the id of the entry that
   * produced the current pixels, so "has this changed since it was saved?" is a single
   * comparison that stays correct across undo and redo.
   */

  var MAX_HISTORY = 200;
  var MAX_HISTORY_BYTES = 96 * 1024 * 1024;
  var TRANSPARENT = [0, 0, 0, 0];

  var layerIds = 0;

  function createLayer(width, height, name, data) {
    return {
      id: "layer-" + (++layerIds),
      name: name,
      visible: true,
      opacity: 1,
      data: data ? new Uint8ClampedArray(data) : new Uint8ClampedArray(width * height * 4)
    };
  }

  function clamp(value, min, max) {
    return value < min ? min : value > max ? max : value;
  }

  function TextureDocument(width, height, rgba) {
    if (!(width > 0 && height > 0)) throw new Error("A texture needs a positive size.");
    if (rgba && rgba.length !== width * height * 4) throw new Error("Pixel data does not match the texture size.");
    this.width = width;
    this.height = height;
    this.layers = [createLayer(width, height, "Base", rgba)];
    this.activeIndex = 0;
    this.undoStack = [];
    this.redoStack = [];
    this.historyBytes = 0;
    this.historyFloor = 0;
    this.stateId = 0;
    this.nextStateId = 1;
    this.version = 0;
    this.structureVersion = 0;
    this.damage = null;
    this.change = null;
    this.listeners = [];
  }

  var proto = TextureDocument.prototype;

  // ——— events and damage ———

  proto.onChange = function (listener) {
    this.listeners.push(listener);
    var listeners = this.listeners;
    return function () {
      var index = listeners.indexOf(listener);
      if (index >= 0) listeners.splice(index, 1);
    };
  };

  proto.emit = function (kind) {
    this.version++;
    for (var i = 0; i < this.listeners.length; i++) this.listeners[i](kind, this);
  };

  proto.damageRect = function (x0, y0, x1, y1) {
    var d = this.damage;
    if (d === "all") return;
    if (!d) this.damage = { x0: x0, y0: y0, x1: x1, y1: y1 };
    else {
      if (x0 < d.x0) d.x0 = x0;
      if (y0 < d.y0) d.y0 = y0;
      if (x1 > d.x1) d.x1 = x1;
      if (y1 > d.y1) d.y1 = y1;
    }
  };

  proto.damageAll = function () {
    this.damage = "all";
  };

  /** Returns the region changed since the last call ({x0,y0,x1,y1}, "all" or null). */
  proto.takeDamage = function () {
    var damage = this.damage;
    this.damage = null;
    return damage;
  };

  // ——— layers ———

  proto.activeLayer = function () {
    return this.layers[this.activeIndex];
  };

  proto.setActiveIndex = function (index) {
    if (index < 0 || index >= this.layers.length || index === this.activeIndex) return;
    this.endChange();
    this.activeIndex = index;
    this.emit("active");
  };

  proto.findLayer = function (id) {
    for (var i = 0; i < this.layers.length; i++) if (this.layers[i].id === id) return this.layers[i];
    return null;
  };

  // ——— pixel changes ———

  /**
   * Opens a pixel change on one layer. Edits made until endChange() become one undo step.
   * The layer is copied lazily on the first write so the change can be diffed or reverted.
   */
  proto.beginChange = function (label, layerIndex) {
    this.endChange();
    var layer = this.layers[layerIndex == null ? this.activeIndex : layerIndex];
    this.change = { label: label, layer: layer, original: null, mask: null, x0: Infinity, y0: Infinity, x1: -1, y1: -1 };
  };

  proto.hasChange = function () {
    return !!this.change;
  };

  /** Writes one pixel inside the open change. Returns true when the pixel changed. */
  proto.setPixel = function (x, y, r, g, b, a) {
    if (x < 0 || y < 0 || x >= this.width || y >= this.height) return false;
    var change = this.change;
    if (!change) throw new Error("setPixel called outside a change");
    var data = change.layer.data;
    var o = (y * this.width + x) * 4;
    if (data[o] === r && data[o + 1] === g && data[o + 2] === b && data[o + 3] === a) return false;
    if (!change.original) change.original = new Uint8ClampedArray(data);
    data[o] = r;
    data[o + 1] = g;
    data[o + 2] = b;
    data[o + 3] = a;
    if (x < change.x0) change.x0 = x;
    if (y < change.y0) change.y0 = y;
    if (x > change.x1) change.x1 = x;
    if (y > change.y1) change.y1 = y;
    this.damageRect(x, y, x, y);
    return true;
  };

  /** Marks a pixel as handled in this change; false when it already was (stable noise brush). */
  proto.claimPixel = function (x, y) {
    var change = this.change;
    if (!change) return true;
    if (!change.mask) change.mask = new Uint8Array(this.width * this.height);
    var key = y * this.width + x;
    if (change.mask[key]) return false;
    change.mask[key] = 1;
    return true;
  };

  /** Commits the open change as an undo step. Returns the history entry or null when nothing changed. */
  proto.endChange = function () {
    var change = this.change;
    this.change = null;
    if (!change || !change.original) return null;
    var w = change.x1 - change.x0 + 1;
    var h = change.y1 - change.y0 + 1;
    var before = new Uint8ClampedArray(w * h * 4);
    var after = new Uint8ClampedArray(w * h * 4);
    var data = change.layer.data;
    var changed = false;
    for (var y = 0; y < h; y++) {
      var from = ((change.y0 + y) * this.width + change.x0) * 4;
      before.set(change.original.subarray(from, from + w * 4), y * w * 4);
      after.set(data.subarray(from, from + w * 4), y * w * 4);
    }
    for (var i = 0; i < before.length && !changed; i++) if (before[i] !== after[i]) changed = true;
    if (!changed) {
      this.emit("pixels");
      return null;
    }
    return this.pushHistory({
      type: "pixels",
      label: change.label,
      layerId: change.layer.id,
      x: change.x0,
      y: change.y0,
      w: w,
      h: h,
      before: before,
      after: after,
      bytes: before.length * 2
    });
  };

  /** Reverts everything written since beginChange() without recording history. */
  proto.cancelChange = function () {
    var change = this.change;
    this.change = null;
    if (!change || !change.original) return;
    var data = change.layer.data;
    for (var y = change.y0; y <= change.y1; y++) {
      var from = (y * this.width + change.x0) * 4;
      var to = (y * this.width + change.x1 + 1) * 4;
      data.set(change.original.subarray(from, to), from);
    }
    this.damageRect(change.x0, change.y0, change.x1, change.y1);
    this.emit("pixels");
  };

  // ——— history ———

  proto.pushHistory = function (entry) {
    entry.id = this.nextStateId++;
    this.undoStack.push(entry);
    this.historyBytes += entry.bytes || 0;
    for (var i = 0; i < this.redoStack.length; i++) this.historyBytes -= this.redoStack[i].bytes || 0;
    this.redoStack = [];
    while (this.undoStack.length > MAX_HISTORY ||
      (this.historyBytes > MAX_HISTORY_BYTES && this.undoStack.length > 1)) {
      var dropped = this.undoStack.shift();
      this.historyBytes -= dropped.bytes || 0;
      // The state just after the oldest remaining step is now the bottom of history.
      this.historyFloor = dropped.id;
    }
    this.stateId = entry.id;
    this.emit("history");
    return entry;
  };

  proto.canUndo = function () {
    return this.undoStack.length > 0;
  };

  proto.canRedo = function () {
    return this.redoStack.length > 0;
  };

  proto.undoLabel = function () {
    var entry = this.undoStack[this.undoStack.length - 1];
    return entry ? entry.label : "";
  };

  proto.redoLabel = function () {
    var entry = this.redoStack[this.redoStack.length - 1];
    return entry ? entry.label : "";
  };

  proto.undo = function () {
    this.endChange();
    var entry = this.undoStack.pop();
    if (!entry) return false;
    this.applyEntry(entry, "before");
    this.redoStack.push(entry);
    this.stateId = this.undoStack.length ? this.undoStack[this.undoStack.length - 1].id : this.historyFloor;
    this.emit("history");
    return true;
  };

  proto.redo = function () {
    this.endChange();
    var entry = this.redoStack.pop();
    if (!entry) return false;
    this.applyEntry(entry, "after");
    this.undoStack.push(entry);
    this.stateId = entry.id;
    this.emit("history");
    return true;
  };

  proto.applyEntry = function (entry, side) {
    if (entry.type === "pixels") {
      var layer = this.findLayer(entry.layerId);
      if (!layer) return;
      var patch = entry[side];
      for (var y = 0; y < entry.h; y++) {
        layer.data.set(patch.subarray(y * entry.w * 4, (y + 1) * entry.w * 4), ((entry.y + y) * this.width + entry.x) * 4);
      }
      this.damageRect(entry.x, entry.y, entry.x + entry.w - 1, entry.y + entry.h - 1);
    } else if (entry.type === "props") {
      var target = this.findLayer(entry.layerId);
      if (!target) return;
      target.visible = entry[side].visible;
      target.opacity = entry[side].opacity;
      this.damageAll();
    } else if (entry.type === "doc") {
      this.restore(entry[side]);
    }
  };

  proto.snapshot = function () {
    return {
      width: this.width,
      height: this.height,
      activeIndex: this.activeIndex,
      layers: this.layers.map(function (layer) {
        return { id: layer.id, name: layer.name, visible: layer.visible, opacity: layer.opacity, data: new Uint8ClampedArray(layer.data) };
      })
    };
  };

  proto.restore = function (snapshot) {
    this.width = snapshot.width;
    this.height = snapshot.height;
    this.layers = snapshot.layers.map(function (layer) {
      return { id: layer.id, name: layer.name, visible: layer.visible, opacity: layer.opacity, data: new Uint8ClampedArray(layer.data) };
    });
    this.activeIndex = clamp(snapshot.activeIndex, 0, this.layers.length - 1);
    this.structureVersion++;
    this.damageAll();
  };

  /** Runs a mutation that may change size or layers, recording it as one undo step. */
  proto.structural = function (label, mutate) {
    this.endChange();
    var before = this.snapshot();
    mutate.call(this);
    this.structureVersion++;
    this.damageAll();
    var after = this.snapshot();
    var bytes = 0;
    before.layers.concat(after.layers).forEach(function (layer) { bytes += layer.data.length; });
    return this.pushHistory({ type: "doc", label: label, before: before, after: after, bytes: bytes });
  };

  // ——— reading pixels ———

  proto.layerPixel = function (layerIndex, x, y) {
    if (x < 0 || y < 0 || x >= this.width || y >= this.height) return TRANSPARENT.slice();
    var data = this.layers[layerIndex].data;
    var o = (y * this.width + x) * 4;
    return [data[o], data[o + 1], data[o + 2], data[o + 3]];
  };

  /** Writes the visible composite of [x0..x1]×[y0..y1] into `out` (full-size RGBA). */
  proto.compositeInto = function (out, x0, y0, x1, y1) {
    var width = this.width;
    var visible = this.layers.filter(function (layer) { return layer.visible && layer.opacity > 0; });
    if (visible.length === 1 && visible[0].opacity >= 1) {
      var only = visible[0].data;
      for (var row = y0; row <= y1; row++) {
        var start = (row * width + x0) * 4;
        out.set(only.subarray(start, (row * width + x1 + 1) * 4), start);
      }
      return out;
    }
    for (var y = y0; y <= y1; y++) {
      for (var x = x0; x <= x1; x++) {
        var o = (y * width + x) * 4;
        var r = 0, g = 0, b = 0, a = 0;
        for (var i = 0; i < visible.length; i++) {
          var data = visible[i].data;
          var sa = data[o + 3] / 255 * visible[i].opacity;
          if (sa <= 0) continue;
          if (sa >= 1) {
            r = data[o]; g = data[o + 1]; b = data[o + 2]; a = 1;
            continue;
          }
          var outA = sa + a * (1 - sa);
          r = (data[o] * sa + r * a * (1 - sa)) / outA;
          g = (data[o + 1] * sa + g * a * (1 - sa)) / outA;
          b = (data[o + 2] * sa + b * a * (1 - sa)) / outA;
          a = outA;
        }
        if (a <= 0) {
          out[o] = out[o + 1] = out[o + 2] = out[o + 3] = 0;
        } else {
          out[o] = Math.round(r);
          out[o + 1] = Math.round(g);
          out[o + 2] = Math.round(b);
          out[o + 3] = Math.round(a * 255);
        }
      }
    }
    return out;
  };

  /** The flattened image, as it will be written to the PNG. */
  proto.composite = function () {
    return this.compositeInto(new Uint8ClampedArray(this.width * this.height * 4), 0, 0, this.width - 1, this.height - 1);
  };

  proto.compositePixel = function (x, y) {
    if (x < 0 || y < 0 || x >= this.width || y >= this.height) return TRANSPARENT.slice();
    var out = new Uint8ClampedArray(this.width * this.height * 4);
    this.compositeInto(out, x, y, x, y);
    var o = (y * this.width + x) * 4;
    return [out[o], out[o + 1], out[o + 2], out[o + 3]];
  };

  // ——— drawing (call inside beginChange/endChange) ———

  /** The pixels covered by a square brush of `size` centred like the Minecraft mod's tools. */
  function forFootprint(cx, cy, size, fn) {
    var half = Math.floor(size / 2);
    for (var dy = -half; dy < size - half; dy++) {
      for (var dx = -half; dx < size - half; dx++) fn(cx + dx, cy + dy);
    }
  }

  function forLine(x0, y0, x1, y1, fn) {
    var dx = Math.abs(x1 - x0);
    var dy = Math.abs(y1 - y0);
    var sx = x0 < x1 ? 1 : -1;
    var sy = y0 < y1 ? 1 : -1;
    var err = dx - dy;
    for (;;) {
      fn(x0, y0);
      if (x0 === x1 && y0 === y1) break;
      var e2 = 2 * err;
      if (e2 > -dy) { err -= dy; x0 += sx; }
      if (e2 < dx) { err += dx; y0 += sy; }
    }
  }

  /** Snaps an end point to the nearest 45° direction from the start point (Shift+line). */
  function constrainLine(x0, y0, x1, y1) {
    var dx = x1 - x0;
    var dy = y1 - y0;
    var adx = Math.abs(dx);
    var ady = Math.abs(dy);
    if (adx > ady * 2) return [x1, y0];
    if (ady > adx * 2) return [x0, y1];
    var d = Math.max(adx, ady);
    return [x0 + (dx < 0 ? -d : d), y0 + (dy < 0 ? -d : d)];
  }

  /** The point plus its mirror images; `mirror` is { x: bool, y: bool }. */
  proto.mirrorPoints = function (x, y, mirror) {
    var points = [[x, y]];
    if (!mirror) return points;
    var mx = this.width - 1 - x;
    var my = this.height - 1 - y;
    if (mirror.x && mx !== x) points.push([mx, y]);
    if (mirror.y && my !== y) points.push([x, my]);
    if (mirror.x && mirror.y && mx !== x && my !== y) points.push([mx, my]);
    return points;
  };

  /**
   * Paints a brush footprint at (x, y). `paint.color` is [r,g,b,a]; `paint.variation`
   * (0..1) randomises brightness per pixel like the mod's brush, and each pixel is only
   * varied once per stroke so the noise does not shimmer while dragging.
   */
  proto.stamp = function (x, y, paint) {
    var self = this;
    var size = paint.size || 1;
    // Mirror each painted pixel rather than the brush centre: an even-sized footprint is
    // not symmetric around its centre, so mirroring the centre would land a pixel off.
    forFootprint(x, y, size, function (fx, fy) {
      self.mirrorPoints(fx, fy, paint.mirror).forEach(function (point) {
        var px = point[0], py = point[1];
        if (px < 0 || py < 0 || px >= self.width || py >= self.height) return;
        var c = paint.color;
        if (paint.variation > 0) {
          if (!self.claimPixel(px, py)) return;
          c = vary(c, paint.variation, paint.random || Math.random);
        }
        self.setPixel(px, py, c[0], c[1], c[2], c[3]);
      });
    });
  };

  proto.strokeLine = function (x0, y0, x1, y1, paint) {
    var self = this;
    forLine(x0, y0, x1, y1, function (x, y) { self.stamp(x, y, paint); });
  };

  /** Rectangle between two corners; outlined with the brush size, or filled. */
  proto.rect = function (x0, y0, x1, y1, paint, filled) {
    var left = Math.min(x0, x1), right = Math.max(x0, x1);
    var top = Math.min(y0, y1), bottom = Math.max(y0, y1);
    var thickness = Math.max(1, paint.size || 1);
    var self = this;
    var plain = { color: paint.color, variation: paint.variation, random: paint.random, mirror: paint.mirror, size: 1 };
    for (var y = top; y <= bottom; y++) {
      for (var x = left; x <= right; x++) {
        var edge = x - left < thickness || right - x < thickness || y - top < thickness || bottom - y < thickness;
        if (filled || edge) self.stamp(x, y, plain);
      }
    }
  };

  function vary(color, variation, random) {
    var offset = (random() * 2 - 1) * variation;
    return [
      clamp(Math.round(color[0] + color[0] * offset), 0, 255),
      clamp(Math.round(color[1] + color[1] * offset), 0, 255),
      clamp(Math.round(color[2] + color[2] * offset), 0, 255),
      color[3]
    ];
  }

  function sameColor(data, o, r, g, b, a) {
    // Every fully transparent pixel looks the same, whatever RGB it happens to store.
    if (a === 0) return data[o + 3] === 0;
    return data[o] === r && data[o + 1] === g && data[o + 2] === b && data[o + 3] === a;
  }

  /**
   * Bucket fill on the active layer. Contiguous fills the 4-connected region under the
   * cursor; otherwise every pixel of that colour on the layer is replaced.
   */
  proto.fill = function (x, y, color, contiguous) {
    if (x < 0 || y < 0 || x >= this.width || y >= this.height) return 0;
    var width = this.width, height = this.height;
    var data = this.activeLayer().data;
    var o = (y * width + x) * 4;
    var tr = data[o], tg = data[o + 1], tb = data[o + 2], ta = data[o + 3];
    if (sameColor(data, o, color[0], color[1], color[2], color[3])) return 0;
    var count = 0;
    if (!contiguous) {
      for (var i = 0; i < width * height; i++) {
        if (sameColor(data, i * 4, tr, tg, tb, ta)) {
          if (this.setPixel(i % width, (i / width) | 0, color[0], color[1], color[2], color[3])) count++;
        }
      }
      return count;
    }
    var visited = new Uint8Array(width * height);
    var stack = [x, y];
    while (stack.length) {
      var py = stack.pop();
      var px = stack.pop();
      var key = py * width + px;
      if (visited[key]) continue;
      visited[key] = 1;
      if (!sameColor(data, key * 4, tr, tg, tb, ta)) continue;
      if (this.setPixel(px, py, color[0], color[1], color[2], color[3])) count++;
      if (px > 0) stack.push(px - 1, py);
      if (px < width - 1) stack.push(px + 1, py);
      if (py > 0) stack.push(px, py - 1);
      if (py < height - 1) stack.push(px, py + 1);
    }
    return count;
  };

  // ——— regions (selection) ———

  proto.readRegion = function (layerIndex, x, y, w, h) {
    var out = new Uint8ClampedArray(w * h * 4);
    var data = this.layers[layerIndex].data;
    for (var j = 0; j < h; j++) {
      for (var i = 0; i < w; i++) {
        var sx = x + i, sy = y + j;
        if (sx < 0 || sy < 0 || sx >= this.width || sy >= this.height) continue;
        var from = (sy * this.width + sx) * 4;
        var to = (j * w + i) * 4;
        out[to] = data[from]; out[to + 1] = data[from + 1]; out[to + 2] = data[from + 2]; out[to + 3] = data[from + 3];
      }
    }
    return out;
  };

  proto.clearRegion = function (x, y, w, h) {
    for (var j = 0; j < h; j++) for (var i = 0; i < w; i++) this.setPixel(x + i, y + j, 0, 0, 0, 0);
  };

  /** Writes a block of pixels; transparent source pixels leave the layer untouched. */
  proto.writeRegion = function (x, y, w, h, pixels) {
    for (var j = 0; j < h; j++) {
      for (var i = 0; i < w; i++) {
        var o = (j * w + i) * 4;
        if (pixels[o + 3] === 0) continue;
        this.setPixel(x + i, y + j, pixels[o], pixels[o + 1], pixels[o + 2], pixels[o + 3]);
      }
    }
  };

  // ——— colour adjustment ———

  /**
   * Shifts hue (degrees) and scales saturation/lightness (-100..100) of every visible
   * pixel on the active layer, optionally limited to a rectangle. Alpha is preserved.
   */
  proto.adjustColors = function (params, rect) {
    var data = this.activeLayer().data;
    var x0 = rect ? Math.max(0, rect.x) : 0;
    var y0 = rect ? Math.max(0, rect.y) : 0;
    var x1 = rect ? Math.min(this.width, rect.x + rect.w) - 1 : this.width - 1;
    var y1 = rect ? Math.min(this.height, rect.y + rect.h) - 1 : this.height - 1;
    var hue = (params.hue || 0) / 360;
    var sat = (params.saturation || 0) / 100;
    var light = (params.lightness || 0) / 100;
    for (var y = y0; y <= y1; y++) {
      for (var x = x0; x <= x1; x++) {
        var o = (y * this.width + x) * 4;
        var a = data[o + 3];
        if (a === 0) continue;
        var hsl = rgbToHsl(data[o], data[o + 1], data[o + 2]);
        var h = (hsl[0] + hue) % 1;
        if (h < 0) h += 1;
        var s = sat >= 0 ? hsl[1] + (1 - hsl[1]) * sat : hsl[1] * (1 + sat);
        var l = light >= 0 ? hsl[2] + (1 - hsl[2]) * light : hsl[2] * (1 + light);
        var rgb = hslToRgb(h, clamp(s, 0, 1), clamp(l, 0, 1));
        this.setPixel(x, y, rgb[0], rgb[1], rgb[2], a);
      }
    }
  };

  // ——— whole-document transforms (each is one undo step) ———

  function remapLayers(doc, newWidth, newHeight, map) {
    var oldWidth = doc.width, oldHeight = doc.height;
    doc.layers.forEach(function (layer) {
      var next = new Uint8ClampedArray(newWidth * newHeight * 4);
      for (var y = 0; y < oldHeight; y++) {
        for (var x = 0; x < oldWidth; x++) {
          var target = map(x, y);
          if (!target) continue;
          var tx = target[0], ty = target[1];
          if (tx < 0 || ty < 0 || tx >= newWidth || ty >= newHeight) continue;
          var from = (y * oldWidth + x) * 4;
          var to = (ty * newWidth + tx) * 4;
          next[to] = layer.data[from]; next[to + 1] = layer.data[from + 1];
          next[to + 2] = layer.data[from + 2]; next[to + 3] = layer.data[from + 3];
        }
      }
      layer.data = next;
    });
    doc.width = newWidth;
    doc.height = newHeight;
  }

  proto.flipHorizontal = function () {
    var w = this.width;
    return this.structural("Flip horizontally", function () {
      remapLayers(this, this.width, this.height, function (x, y) { return [w - 1 - x, y]; });
    });
  };

  proto.flipVertical = function () {
    var h = this.height;
    return this.structural("Flip vertically", function () {
      remapLayers(this, this.width, this.height, function (x, y) { return [x, h - 1 - y]; });
    });
  };

  proto.rotate = function (clockwise) {
    var w = this.width, h = this.height;
    return this.structural(clockwise ? "Rotate right" : "Rotate left", function () {
      remapLayers(this, h, w, clockwise
        ? function (x, y) { return [h - 1 - y, x]; }
        : function (x, y) { return [y, w - 1 - x]; });
    });
  };

  /** Wraps the image around by (dx, dy) – handy for checking how a block texture tiles. */
  proto.offset = function (dx, dy) {
    var w = this.width, h = this.height;
    return this.structural("Offset", function () {
      remapLayers(this, w, h, function (x, y) {
        return [((x + dx) % w + w) % w, ((y + dy) % h + h) % h];
      });
    });
  };

  /** Changes the canvas size, keeping pixels anchored (anchorX/anchorY: 0 = left/top, 0.5 = centre, 1 = right/bottom). */
  proto.resizeCanvas = function (newWidth, newHeight, anchorX, anchorY) {
    var ox = Math.round((newWidth - this.width) * (anchorX == null ? 0.5 : anchorX));
    var oy = Math.round((newHeight - this.height) * (anchorY == null ? 0.5 : anchorY));
    return this.structural("Resize canvas", function () {
      remapLayers(this, newWidth, newHeight, function (x, y) { return [x + ox, y + oy]; });
    });
  };

  /** Nearest-neighbour scale, the only resampling that keeps pixel art crisp. */
  proto.scaleImage = function (newWidth, newHeight) {
    return this.structural("Scale image", function () {
      var oldWidth = this.width, oldHeight = this.height;
      this.layers.forEach(function (layer) {
        var next = new Uint8ClampedArray(newWidth * newHeight * 4);
        for (var y = 0; y < newHeight; y++) {
          var sy = Math.min(oldHeight - 1, Math.floor(y * oldHeight / newHeight));
          for (var x = 0; x < newWidth; x++) {
            var sx = Math.min(oldWidth - 1, Math.floor(x * oldWidth / newWidth));
            var from = (sy * oldWidth + sx) * 4;
            var to = (y * newWidth + x) * 4;
            next[to] = layer.data[from]; next[to + 1] = layer.data[from + 1];
            next[to + 2] = layer.data[from + 2]; next[to + 3] = layer.data[from + 3];
          }
        }
        layer.data = next;
      });
      this.width = newWidth;
      this.height = newHeight;
    });
  };

  /** Replaces all pixels with `rgba` (same size) as one undo step, e.g. reverting to the saved file. */
  proto.replacePixels = function (label, width, height, rgba) {
    return this.structural(label, function () {
      this.width = width;
      this.height = height;
      this.layers = [createLayer(width, height, "Base", rgba)];
      this.activeIndex = 0;
    });
  };

  // ——— layer operations ———

  proto.addLayer = function () {
    var name = "Layer " + (this.layers.length + 1);
    return this.structural("Add layer", function () {
      var at = this.activeIndex + 1;
      this.layers.splice(at, 0, createLayer(this.width, this.height, name));
      this.activeIndex = at;
    });
  };

  proto.duplicateLayer = function (index) {
    var source = this.layers[index];
    if (!source) return null;
    return this.structural("Duplicate layer", function () {
      var copy = createLayer(this.width, this.height, source.name + " copy", source.data);
      copy.visible = source.visible;
      copy.opacity = source.opacity;
      this.layers.splice(index + 1, 0, copy);
      this.activeIndex = index + 1;
    });
  };

  proto.removeLayer = function (index) {
    if (this.layers.length <= 1 || !this.layers[index]) return null;
    return this.structural("Delete layer", function () {
      this.layers.splice(index, 1);
      this.activeIndex = clamp(this.activeIndex >= index ? this.activeIndex - 1 : this.activeIndex, 0, this.layers.length - 1);
    });
  };

  proto.moveLayer = function (index, delta) {
    var target = index + delta;
    if (!this.layers[index] || target < 0 || target >= this.layers.length) return null;
    return this.structural(delta > 0 ? "Move layer up" : "Move layer down", function () {
      var layer = this.layers.splice(index, 1)[0];
      this.layers.splice(target, 0, layer);
      this.activeIndex = target;
    });
  };

  /** Blends a visible layer into the one below it. */
  proto.mergeDown = function (index) {
    var upper = this.layers[index];
    var lower = this.layers[index - 1];
    if (!upper || !lower || !upper.visible) return null;
    return this.structural("Merge down", function () {
      var pair = new TextureDocument(this.width, this.height, lower.data);
      // Blend into the lower layer's own pixels; its opacity setting stays on the layer.
      pair.layers.push({ id: "merge", name: "", visible: true, opacity: upper.opacity, data: upper.data });
      lower.data = pair.composite();
      this.layers.splice(index, 1);
      this.activeIndex = index - 1;
    });
  };

  /** Visibility/opacity change as one undo step. */
  proto.setLayerProps = function (index, props) {
    var layer = this.layers[index];
    if (!layer) return null;
    var before = { visible: layer.visible, opacity: layer.opacity };
    var after = {
      visible: props.visible == null ? layer.visible : !!props.visible,
      opacity: props.opacity == null ? layer.opacity : clamp(props.opacity, 0, 1)
    };
    if (before.visible === after.visible && before.opacity === after.opacity) return null;
    this.endChange();
    layer.visible = after.visible;
    layer.opacity = after.opacity;
    this.damageAll();
    return this.pushHistory({ type: "props", label: "Layer settings", layerId: layer.id, before: before, after: after, bytes: 64 });
  };

  /** Live opacity while a slider is dragged; commit with setLayerProps. */
  proto.previewLayerOpacity = function (index, opacity) {
    var layer = this.layers[index];
    if (!layer) return;
    layer.opacity = clamp(opacity, 0, 1);
    this.damageAll();
    this.emit("pixels");
  };

  /** Layer names are not part of the PNG, so renaming is neither undoable nor unsaved work. */
  proto.renameLayer = function (index, name) {
    var layer = this.layers[index];
    var clean = String(name || "").trim();
    if (!layer || !clean || clean === layer.name) return;
    layer.name = clean.slice(0, 40);
    this.emit("active");
  };

  // ——— colours ———

  function toHex2(value) {
    var hex = clamp(Math.round(value), 0, 255).toString(16);
    return hex.length === 1 ? "0" + hex : hex;
  }

  /** "#rrggbb", or "#rrggbbaa" when the colour is not fully opaque (or `withAlpha`). */
  function toHex(color, withAlpha) {
    var hex = "#" + toHex2(color[0]) + toHex2(color[1]) + toHex2(color[2]);
    return withAlpha || color[3] !== 255 ? hex + toHex2(color[3]) : hex;
  }

  /** Parses #rgb, #rgba, #rrggbb or #rrggbbaa (the # is optional). Returns [r,g,b,a] or null. */
  function parseHex(text) {
    var hex = String(text || "").trim().replace(/^#/, "");
    if (!/^[0-9a-f]+$/i.test(hex)) return null;
    if (hex.length === 3 || hex.length === 4) hex = hex.split("").map(function (c) { return c + c; }).join("");
    if (hex.length !== 6 && hex.length !== 8) return null;
    var value = [];
    for (var i = 0; i < hex.length; i += 2) value.push(parseInt(hex.slice(i, i + 2), 16));
    if (value.length === 3) value.push(255);
    return value;
  }

  function rgbToHsv(r, g, b) {
    r /= 255; g /= 255; b /= 255;
    var max = Math.max(r, g, b), min = Math.min(r, g, b);
    var d = max - min;
    var h = 0;
    if (d !== 0) {
      if (max === r) h = ((g - b) / d + (g < b ? 6 : 0)) / 6;
      else if (max === g) h = ((b - r) / d + 2) / 6;
      else h = ((r - g) / d + 4) / 6;
    }
    return [h, max === 0 ? 0 : d / max, max];
  }

  function hsvToRgb(h, s, v) {
    var i = Math.floor(h * 6);
    var f = h * 6 - i;
    var p = v * (1 - s), q = v * (1 - f * s), t = v * (1 - (1 - f) * s);
    var rgb;
    switch (((i % 6) + 6) % 6) {
      case 0: rgb = [v, t, p]; break;
      case 1: rgb = [q, v, p]; break;
      case 2: rgb = [p, v, t]; break;
      case 3: rgb = [p, q, v]; break;
      case 4: rgb = [t, p, v]; break;
      default: rgb = [v, p, q];
    }
    return [Math.round(rgb[0] * 255), Math.round(rgb[1] * 255), Math.round(rgb[2] * 255)];
  }

  function rgbToHsl(r, g, b) {
    r /= 255; g /= 255; b /= 255;
    var max = Math.max(r, g, b), min = Math.min(r, g, b);
    var l = (max + min) / 2;
    var d = max - min;
    if (d === 0) return [0, 0, l];
    var s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
    var h;
    if (max === r) h = ((g - b) / d + (g < b ? 6 : 0)) / 6;
    else if (max === g) h = ((b - r) / d + 2) / 6;
    else h = ((r - g) / d + 4) / 6;
    return [h, s, l];
  }

  function hslToRgb(h, s, l) {
    if (s === 0) {
      var gray = Math.round(l * 255);
      return [gray, gray, gray];
    }
    var q = l < 0.5 ? l * (1 + s) : l + s - l * s;
    var p = 2 * l - q;
    function channel(t) {
      if (t < 0) t += 1;
      if (t > 1) t -= 1;
      if (t < 1 / 6) return p + (q - p) * 6 * t;
      if (t < 1 / 2) return q;
      if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
      return p;
    }
    return [Math.round(channel(h + 1 / 3) * 255), Math.round(channel(h) * 255), Math.round(channel(h - 1 / 3) * 255)];
  }

  /** Most frequent non-transparent colours of an RGBA buffer, most common first. */
  function collectColors(rgba, limit) {
    var counts = new Map();
    for (var o = 0; o < rgba.length; o += 4) {
      if (rgba[o + 3] === 0) continue;
      var key = ((rgba[o] << 24) | (rgba[o + 1] << 16) | (rgba[o + 2] << 8) | rgba[o + 3]) >>> 0;
      counts.set(key, (counts.get(key) || 0) + 1);
    }
    return Array.from(counts.entries())
      .sort(function (a, b) { return b[1] - a[1] || a[0] - b[0]; })
      .slice(0, limit || 64)
      .map(function (entry) {
        var key = entry[0];
        return [key >>> 24, (key >>> 16) & 255, (key >>> 8) & 255, key & 255];
      });
  }

  /** Frames of a vertical animation strip (Minecraft .png + .mcmeta layout), or 1. */
  function stripFrames(width, height, frameHeight) {
    var size = frameHeight || width;
    if (!size || height <= size || height % size !== 0) return 1;
    return height / size;
  }

  return {
    TextureDocument: TextureDocument,
    forLine: forLine,
    forFootprint: forFootprint,
    constrainLine: constrainLine,
    toHex: toHex,
    parseHex: parseHex,
    rgbToHsv: rgbToHsv,
    hsvToRgb: hsvToRgb,
    rgbToHsl: rgbToHsl,
    hslToRgb: hslToRgb,
    collectColors: collectColors,
    stripFrames: stripFrames
  };
});
