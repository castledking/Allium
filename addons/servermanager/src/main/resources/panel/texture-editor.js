/**
 * Texture editor pane for PNG files in the ServerManager web editor.
 *
 * Owns its DOM inside the pane element it is created with. The host (editor.js) supplies
 * documents (CastledTexture.TextureDocument) and is told about history changes so it can
 * track unsaved files; saving is the host's job.
 */
(function (root) {
  "use strict";

  var Texture = root.CastledTexture;

  var PREFS_KEY = "castled.textureEditor.prefs";
  var RECENT_KEY = "castled.textureEditor.recent";
  var ZOOM_LEVELS = [0.25, 0.5, 1, 2, 3, 4, 5, 6, 8, 10, 12, 16, 20, 24, 32, 40, 48, 64];
  var TRANSPARENT = [0, 0, 0, 0];

  // The Minecraft mod's default palette, followed by a transparent swatch.
  var BASE_PALETTE = [
    "#000000", "#404040", "#808080", "#c0c0c0", "#ffffff",
    "#ff0000", "#ff8000", "#ffff00", "#80ff00", "#00ff00", "#00ff80", "#00ffff", "#0080ff",
    "#0000ff", "#8000ff", "#ff00ff", "#ff0080",
    "#800000", "#804000", "#808000", "#408000", "#008000", "#008040", "#008080", "#004080",
    "#000080", "#400080", "#800080", "#800040",
    "#ffb3b3", "#ffd9b3", "#ffffb3", "#b3ffb3", "#b3ffff", "#00000000"
  ];

  function svg(body) {
    return '<svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" stroke-linejoin="round">' + body + "</svg>";
  }

  var ICONS = {
    pencil: svg('<path d="M11.5 1.8l2.7 2.7L5 13.7 1.8 14.2l.5-3.2z"/><path d="M9.6 3.7l2.7 2.7"/>'),
    brush: svg('<path d="M14.2 1.8 8.6 7.4"/><path d="M7.7 8.3c-1.5-.5-3 .6-3 2.3 0 1.2-.8 2-2.4 2.6 2.9 1 6.3.1 6.3-2.6 0-.9-.3-1.7-.9-2.3z" fill="currentColor" stroke="none"/><circle cx="12.6" cy="10.2" r=".9" fill="currentColor" stroke="none"/><circle cx="10.6" cy="13.4" r=".9" fill="currentColor" stroke="none"/><circle cx="14.2" cy="13.6" r=".7" fill="currentColor" stroke="none"/>'),
    eraser: svg('<path d="M9.6 2.4l4 4-6.8 6.8H4.4L2 10.8z"/><path d="M5.7 6.3l4 4"/><path d="M7.8 13.6h6.4"/>'),
    fill: svg('<path d="M6.8 2.2 12.8 8.2 7.9 13.1 1.9 7.1z"/><path d="M1.9 7.1h10.9"/><path d="M14.2 10.4s1.3 1.6 1.3 2.5a1.3 1.3 0 0 1-2.6 0c0-.9 1.3-2.5 1.3-2.5z" fill="currentColor" stroke="none"/>'),
    eyedropper: svg('<path d="M10.2 1.9a1.8 1.8 0 0 1 2.5 0l1.4 1.4a1.8 1.8 0 0 1 0 2.5l-1.6 1.6-3.9-3.9z" fill="currentColor" stroke="none"/><path d="M9.3 5.3 2.8 11.8l-.6 2 2-.6 6.5-6.5"/>'),
    line: svg('<path d="M3.5 12.5l9-9"/><rect x="1.4" y="11.4" width="3.2" height="3.2" fill="currentColor" stroke="none"/><rect x="11.4" y="1.4" width="3.2" height="3.2" fill="currentColor" stroke="none"/>'),
    rect: svg('<rect x="2.3" y="3.3" width="11.4" height="9.4"/>'),
    select: svg('<rect x="2.3" y="2.3" width="11.4" height="11.4" stroke-dasharray="2.2 1.9"/>'),
    undo: svg('<path d="M5.2 3.2 2.2 6.2l3 3"/><path d="M2.6 6.2h7a3.9 3.9 0 0 1 0 7.8H7.2"/>'),
    redo: svg('<path d="M10.8 3.2l3 3-3 3"/><path d="M13.4 6.2h-7a3.9 3.9 0 0 0 0 7.8h2.4"/>'),
    swap: svg('<path d="M4.5 2.5v8"/><path d="M2.3 8.3 4.5 10.5l2.2-2.2"/><path d="M11.5 13.5v-8"/><path d="M9.3 7.7l2.2-2.2 2.2 2.2"/>')
  };

  var TOOLS = [
    { id: "pencil", label: "Pencil", key: "b", hint: "Left: primary · Right: secondary · Shift-click: straight line · Alt: pick colour" },
    { id: "brush", label: "Noise brush", key: "v", hint: "Paints with random brightness, like the in-game editor's brush" },
    { id: "eraser", label: "Eraser", key: "e", hint: "Erases to transparent · Shift-click: straight line" },
    { id: "fill", label: "Fill", key: "f", hint: "Fills the area under the cursor · untick Contiguous to replace a colour everywhere" },
    { id: "eyedropper", label: "Eyedropper", key: "i", hint: "Left: pick primary · Right: pick secondary" },
    { id: "line", label: "Line", key: "l", hint: "Drag to draw a line · Shift snaps to 45°" },
    { id: "rect", label: "Rectangle", key: "r", hint: "Drag to draw a rectangle · Shift makes a square" },
    { id: "select", label: "Select", key: "s", hint: "Drag to select · drag inside to move (Alt copies) · arrows nudge · Del clears · Ctrl+C/X/V" }
  ];

  var STAMP_TOOLS = { pencil: true, brush: true, eraser: true, line: true, rect: true };

  function clamp(value, min, max) {
    return value < min ? min : value > max ? max : value;
  }

  function colorCss(color) {
    return "rgba(" + color[0] + "," + color[1] + "," + color[2] + "," + (color[3] / 255).toFixed(3) + ")";
  }

  function sameColor(a, b) {
    return a[0] === b[0] && a[1] === b[1] && a[2] === b[2] && a[3] === b[3];
  }

  /** Buttons keep their own Space/Enter behaviour. */
  function isButton(target) {
    return !!target && (target.tagName === "BUTTON" || target.tagName === "A");
  }

  function isTextInput(target) {
    if (!target) return false;
    var tag = target.tagName;
    return tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || target.isContentEditable;
  }

  function readJson(key, fallback) {
    try {
      var value = JSON.parse(localStorage.getItem(key));
      return value == null ? fallback : value;
    } catch (e) {
      return fallback;
    }
  }

  function writeJson(key, value) {
    try { localStorage.setItem(key, JSON.stringify(value)); } catch (e) { /* storage full or disabled */ }
  }

  function makeCanvas(width, height) {
    var canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    return canvas;
  }

  function el(tag, className, text) {
    var node = document.createElement(tag);
    if (className) node.className = className;
    if (text != null) node.textContent = text;
    return node;
  }

  function TextureEditor(rootEl, host) {
    this.root = rootEl;
    this.host = host || {};
    this.session = null;
    this.unsubscribe = null;
    this.interaction = null;
    this.selection = null;
    this.clipboard = null;
    this.hover = null;
    this.lastPoint = null;
    this.spaceDown = false;
    this.comparing = false;
    this.renderQueued = false;
    this.previewTimer = null;
    this.previewDue = 0;
    this.sideTimer = null;
    this.animTimer = null;
    this.animFrame = 0;
    this.dialog = null;
    this.imageCanvas = null;
    this.imageData = null;
    this.compositeBuffer = null;
    this.bufferKey = "";
    this.baselineCanvas = null;
    this.baselineFor = null;

    var prefs = readJson(PREFS_KEY, {});
    this.tool = TOOLS.some(function (t) { return t.id === prefs.tool; }) ? prefs.tool : "pencil";
    this.primary = Texture.parseHex(prefs.primary) || [74, 158, 70, 255];
    this.secondary = Texture.parseHex(prefs.secondary) || TRANSPARENT.slice();
    this.size = clamp(prefs.size | 0 || 1, 1, 16);
    this.variation = prefs.variation == null ? 0.15 : clamp(+prefs.variation, 0, 0.5);
    this.contiguous = prefs.contiguous !== false;
    this.rectFilled = !!prefs.rectFilled;
    this.mirror = { x: !!(prefs.mirror && prefs.mirror.x), y: !!(prefs.mirror && prefs.mirror.y) };
    this.showGrid = prefs.grid !== false;
    this.previewMode = prefs.previewMode || "item";
    this.previewBg = prefs.previewBg || "checker";
    this.recent = (readJson(RECENT_KEY, []) || []).map(Texture.parseHex).filter(Boolean).slice(0, 16);
    this.hsv = this.hsvFromColor(this.primary, [0, 0, 0]);

    this.build();
  }

  var proto = TextureEditor.prototype;

  // ——— construction ———

  proto.build = function () {
    var self = this;
    var rootEl = this.root;
    rootEl.innerHTML = "";
    rootEl.classList.add("texture-pane");

    var header = el("div", "editor-pane-header texture-header");
    this.pathEl = el("span", "editor-path texture-path");
    var badge = el("span", "editor-node-badge", "Texture editor");
    this.metaEl = el("span", "texture-meta");
    this.saveStateEl = el("span", "texture-save-state");
    this.saveStateEl.setAttribute("role", "status");
    this.compareBtn = this.button("texture-header-btn", "Hold to compare", "Show the last saved version while held (or hold C)");
    header.append(this.pathEl, badge, this.metaEl, this.saveStateEl, this.compareBtn);

    var body = el("div", "texture-body");

    // Tool rail
    var rail = el("div", "texture-rail");
    rail.setAttribute("role", "toolbar");
    rail.setAttribute("aria-label", "Drawing tools");
    rail.setAttribute("aria-orientation", "vertical");
    this.toolButtons = {};
    TOOLS.forEach(function (tool) {
      var btn = self.button("texture-tool", "", tool.label + " (" + tool.key.toUpperCase() + ")");
      btn.innerHTML = ICONS[tool.id];
      btn.dataset.tool = tool.id;
      btn.setAttribute("aria-label", tool.label);
      btn.addEventListener("click", function () { self.setTool(tool.id); });
      self.toolButtons[tool.id] = btn;
      rail.appendChild(btn);
    });
    rail.appendChild(el("div", "texture-rail-sep"));
    this.undoBtn = this.iconButton("texture-tool", ICONS.undo, "Undo (Ctrl+Z)", function () { self.undo(); });
    this.redoBtn = this.iconButton("texture-tool", ICONS.redo, "Redo (Ctrl+Y)", function () { self.redo(); });
    rail.append(this.undoBtn, this.redoBtn);
    rail.appendChild(el("div", "texture-rail-spacer"));
    var swatches = el("div", "texture-color-pair");
    this.primarySwatch = this.button("texture-swatch-big texture-swatch-primary", "", "Primary colour (left click)");
    this.secondarySwatch = this.button("texture-swatch-big texture-swatch-secondary", "", "Secondary colour (right click) – click to edit");
    this.swapBtn = this.iconButton("texture-swap", ICONS.swap, "Swap colours (X)", function () { self.swapColors(); });
    this.primarySwatch.addEventListener("click", function () { self.editingSecondary = false; self.syncColorUi(); });
    this.secondarySwatch.addEventListener("click", function () { self.editingSecondary = true; self.syncColorUi(); });
    swatches.append(this.primarySwatch, this.secondarySwatch, this.swapBtn);
    rail.appendChild(swatches);

    // Centre column: options, stage, status
    var main = el("div", "texture-main");
    this.optionsEl = el("div", "texture-options");
    this.buildOptions(this.optionsEl);
    this.stage = el("div", "texture-stage");
    this.stage.tabIndex = 0;
    this.stage.setAttribute("aria-label", "Texture canvas");
    this.canvas = el("canvas", "texture-canvas");
    this.messageEl = el("div", "texture-stage-message hidden");
    this.stage.append(this.canvas, this.messageEl);
    var status = el("div", "texture-status");
    this.statusPos = el("span", "texture-status-pos", "–");
    this.statusColor = el("span", "texture-status-color");
    this.statusHint = el("span", "texture-status-hint");
    var zoom = el("span", "texture-zoom");
    this.zoomOutBtn = this.button("texture-zoom-btn", "−", "Zoom out (-)");
    this.zoomLabel = this.button("texture-zoom-label", "100%", "Fit to window (0)");
    this.zoomInBtn = this.button("texture-zoom-btn", "+", "Zoom in (+)");
    this.zoomOutBtn.addEventListener("click", function () { self.zoomStep(-1); });
    this.zoomInBtn.addEventListener("click", function () { self.zoomStep(1); });
    this.zoomLabel.addEventListener("click", function () { self.fit(); });
    zoom.append(this.zoomOutBtn, this.zoomLabel, this.zoomInBtn);
    status.append(this.statusPos, this.statusColor, this.statusHint, zoom);
    main.append(this.optionsEl, this.stage, status);

    // Side column: preview, colour, swatches, layers
    var side = el("aside", "texture-side");
    side.append(this.buildPreviewPanel(), this.buildColorPanel(), this.buildSwatchPanel(), this.buildLayerPanel());

    body.append(rail, main, side);
    this.dialogHost = el("div", "texture-dialog hidden");
    this.dialogHost.setAttribute("role", "dialog");
    this.dialogHost.setAttribute("aria-modal", "false");
    rootEl.append(header, body, this.dialogHost);

    this.ctx = this.canvas.getContext("2d");
    this.bindStage();
    this.bindCompare();
    this.syncToolUi();
    this.syncColorUi();
    this.renderSwatches();

    if (typeof ResizeObserver === "function") {
      this.resizeObserver = new ResizeObserver(function () { self.onResize(); });
      this.resizeObserver.observe(this.stage);
    } else {
      window.addEventListener("resize", function () { self.onResize(); });
    }
  };

  proto.button = function (className, text, title) {
    var btn = el("button", className, text);
    btn.type = "button";
    if (title) btn.title = title;
    return btn;
  };

  proto.iconButton = function (className, icon, title, onClick) {
    var btn = this.button(className, "", title);
    btn.innerHTML = icon;
    btn.setAttribute("aria-label", title.replace(/\s*\(.*\)$/, ""));
    btn.addEventListener("click", onClick);
    return btn;
  };

  proto.buildOptions = function (container) {
    var self = this;
    var tool = el("div", "texture-options-group texture-tool-options");

    this.sizeGroup = el("label", "texture-option");
    this.sizeGroup.append(el("span", "texture-option-label", "Size"));
    this.sizeInput = el("input", "texture-number");
    this.sizeInput.type = "number";
    this.sizeInput.min = "1";
    this.sizeInput.max = "16";
    this.sizeInput.title = "Brush size ([ and ])";
    this.sizeInput.addEventListener("input", function () {
      var value = parseInt(self.sizeInput.value, 10);
      if (value >= 1 && value <= 16) self.setSize(value, true);
    });
    this.sizeInput.addEventListener("change", function () { self.setSize(parseInt(self.sizeInput.value, 10) || 1); });
    this.sizeGroup.appendChild(this.sizeInput);

    this.mirrorXBtn = this.toggle("Mirror ↔", "Mirror horizontally", function (on) { self.mirror.x = on; self.savePrefs(); self.requestRender(); });
    this.mirrorYBtn = this.toggle("Mirror ↕", "Mirror vertically", function (on) { self.mirror.y = on; self.savePrefs(); self.requestRender(); });

    this.noiseGroup = el("label", "texture-option");
    this.noiseGroup.append(el("span", "texture-option-label", "Noise"));
    this.noiseInput = el("input", "texture-range");
    this.noiseInput.type = "range";
    this.noiseInput.min = "0";
    this.noiseInput.max = "50";
    this.noiseValue = el("span", "texture-option-value");
    this.noiseInput.addEventListener("input", function () {
      self.variation = parseInt(self.noiseInput.value, 10) / 100;
      self.noiseValue.textContent = self.noiseInput.value + "%";
      self.savePrefs();
    });
    this.noiseGroup.append(this.noiseInput, this.noiseValue);

    this.contiguousBtn = this.toggle("Contiguous", "Only fill the connected area", function (on) { self.contiguous = on; self.savePrefs(); });
    this.filledBtn = this.toggle("Filled", "Fill the rectangle", function (on) { self.rectFilled = on; self.savePrefs(); });
    tool.append(this.sizeGroup, this.mirrorXBtn, this.mirrorYBtn, this.noiseGroup, this.contiguousBtn, this.filledBtn);

    var image = el("div", "texture-options-group texture-image-actions");
    this.gridBtn = this.toggle("Grid", "Show the pixel grid (G)", function (on) { self.showGrid = on; self.savePrefs(); self.requestRender(); });
    var flipH = this.button("texture-action", "Flip ↔", "Flip horizontally");
    var flipV = this.button("texture-action", "Flip ↕", "Flip vertically");
    var rotL = this.button("texture-action", "⟲", "Rotate left");
    var rotR = this.button("texture-action", "⟳", "Rotate right");
    var offset = this.button("texture-action", "Offset ½", "Wrap the image by half its size to check how it tiles");
    var resize = this.button("texture-action", "Resize…", "Resize the canvas or scale the image");
    var adjust = this.button("texture-action", "Adjust colours…", "Shift hue, saturation and lightness");
    this.revertBtn = this.button("texture-action", "Revert", "Go back to the last saved version (undoable)");
    flipH.addEventListener("click", function () { self.docAction(function (doc) { doc.flipHorizontal(); }); });
    flipV.addEventListener("click", function () { self.docAction(function (doc) { doc.flipVertical(); }); });
    rotL.addEventListener("click", function () { self.docAction(function (doc) { doc.rotate(false); }); });
    rotR.addEventListener("click", function () { self.docAction(function (doc) { doc.rotate(true); }); });
    offset.addEventListener("click", function () {
      self.docAction(function (doc) { doc.offset(Math.floor(doc.width / 2), Math.floor(doc.height / 2)); });
    });
    resize.addEventListener("click", function () { self.openResizeDialog(); });
    adjust.addEventListener("click", function () { self.openAdjustDialog(); });
    this.revertBtn.addEventListener("click", function () { self.revert(); });
    image.append(this.gridBtn, flipH, flipV, rotL, rotR, offset, resize, adjust, this.revertBtn);

    container.append(tool, image);
  };

  proto.toggle = function (label, title, onChange) {
    var btn = this.button("texture-toggle", label, title);
    btn.setAttribute("aria-pressed", "false");
    btn.addEventListener("click", function () {
      var on = btn.getAttribute("aria-pressed") !== "true";
      btn.setAttribute("aria-pressed", on ? "true" : "false");
      onChange(on);
    });
    return btn;
  };

  function setPressed(btn, on) {
    btn.setAttribute("aria-pressed", on ? "true" : "false");
  }

  proto.buildPreviewPanel = function () {
    var self = this;
    var panel = el("section", "texture-panel texture-preview-panel");
    var head = el("div", "texture-panel-head");
    head.appendChild(el("h3", "texture-panel-title", "Live preview"));
    var bgs = el("div", "texture-preview-bgs");
    this.previewBgButtons = {};
    [["checker", "Transparent"], ["dark", "Dark"], ["light", "Light"]].forEach(function (entry) {
      var btn = self.button("texture-bg-btn texture-bg-" + entry[0], "", entry[1] + " background");
      btn.setAttribute("aria-label", entry[1] + " background");
      btn.addEventListener("click", function () {
        self.previewBg = entry[0];
        self.savePrefs();
        self.syncPreviewUi();
        self.renderPreview();
      });
      self.previewBgButtons[entry[0]] = btn;
      bgs.appendChild(btn);
    });
    head.appendChild(bgs);
    var tabs = el("div", "texture-preview-tabs");
    tabs.setAttribute("role", "tablist");
    this.previewTabs = {};
    [["item", "Item"], ["tile", "Tiled"], ["block", "Block"], ["anim", "Animation"]].forEach(function (entry) {
      var tab = self.button("texture-preview-tab", entry[1], null);
      tab.setAttribute("role", "tab");
      tab.addEventListener("click", function () {
        self.previewMode = entry[0];
        self.savePrefs();
        self.syncPreviewUi();
        self.renderPreview();
      });
      self.previewTabs[entry[0]] = tab;
      tabs.appendChild(tab);
    });
    this.previewBox = el("div", "texture-preview-box");
    this.previewCanvas = el("canvas", "texture-preview-canvas");
    this.previewBox.appendChild(this.previewCanvas);
    this.previewCaption = el("div", "texture-preview-caption");
    panel.append(head, tabs, this.previewBox, this.previewCaption);
    return panel;
  };

  proto.buildColorPanel = function () {
    var self = this;
    var panel = el("section", "texture-panel texture-color-panel");
    var head = el("div", "texture-panel-head");
    this.colorTitle = el("h3", "texture-panel-title", "Primary colour");
    head.appendChild(this.colorTitle);
    this.svBox = el("div", "texture-sv");
    this.svCursor = el("div", "texture-sv-cursor");
    this.svBox.appendChild(this.svCursor);
    this.hueBar = el("div", "texture-hue");
    this.hueThumb = el("div", "texture-slider-thumb");
    this.hueBar.appendChild(this.hueThumb);
    this.alphaBar = el("div", "texture-alpha");
    this.alphaFill = el("div", "texture-alpha-fill");
    this.alphaThumb = el("div", "texture-slider-thumb");
    this.alphaBar.append(this.alphaFill, this.alphaThumb);
    var row = el("div", "texture-hex-row");
    this.hexInput = el("input", "texture-hex");
    this.hexInput.type = "text";
    this.hexInput.spellcheck = false;
    this.hexInput.autocomplete = "off";
    this.hexInput.setAttribute("aria-label", "Hex colour");
    this.alphaLabel = el("span", "texture-alpha-label");
    row.append(this.hexInput, this.alphaLabel);
    panel.append(head, this.svBox, this.hueBar, this.alphaBar, row);

    this.dragSlider(this.svBox, function (fx, fy) {
      self.hsv[1] = fx;
      self.hsv[2] = 1 - fy;
      self.applyHsv();
    });
    this.dragSlider(this.hueBar, function (fx) {
      self.hsv[0] = Math.min(fx, 0.9999);
      self.applyHsv();
    });
    this.dragSlider(this.alphaBar, function (fx) {
      var color = self.editingColor().slice();
      color[3] = Math.round(fx * 255);
      self.setEditingColor(color, false);
    });
    this.hexInput.addEventListener("input", function () {
      var color = Texture.parseHex(self.hexInput.value);
      if (color) self.setEditingColor(color, true, true);
    });
    this.hexInput.addEventListener("change", function () { self.syncColorUi(); });
    this.hexInput.addEventListener("keydown", function (e) {
      if (e.key === "Enter") { self.hexInput.blur(); self.stage.focus({ preventScroll: true }); }
    });
    return panel;
  };

  proto.buildSwatchPanel = function () {
    var panel = el("section", "texture-panel texture-swatch-panel");
    var make = function (title) {
      var label = el("div", "texture-swatch-label", title);
      var grid = el("div", "texture-swatches");
      panel.append(label, grid);
      return grid;
    };
    this.imageSwatches = make("In this texture");
    this.recentSwatches = make("Recent");
    this.baseSwatches = make("Palette");
    var hint = el("div", "texture-swatch-hint", "Left click: primary · Right click: secondary");
    panel.appendChild(hint);
    return panel;
  };

  proto.buildLayerPanel = function () {
    var self = this;
    var panel = el("section", "texture-panel texture-layer-panel");
    var head = el("div", "texture-panel-head");
    head.appendChild(el("h3", "texture-panel-title", "Layers"));
    var actions = el("div", "texture-layer-actions");
    var add = this.button("texture-mini-btn", "+", "Add layer");
    var dup = this.button("texture-mini-btn", "⧉", "Duplicate layer");
    var up = this.button("texture-mini-btn", "↑", "Move layer up");
    var down = this.button("texture-mini-btn", "↓", "Move layer down");
    this.mergeBtn = this.button("texture-mini-btn", "⤓", "Merge down");
    this.deleteLayerBtn = this.button("texture-mini-btn texture-mini-danger", "✕", "Delete layer");
    add.addEventListener("click", function () { self.docAction(function (doc) { doc.addLayer(); }); });
    dup.addEventListener("click", function () { self.docAction(function (doc) { doc.duplicateLayer(doc.activeIndex); }); });
    up.addEventListener("click", function () { self.docAction(function (doc) { doc.moveLayer(doc.activeIndex, 1); }); });
    down.addEventListener("click", function () { self.docAction(function (doc) { doc.moveLayer(doc.activeIndex, -1); }); });
    this.mergeBtn.addEventListener("click", function () { self.docAction(function (doc) { doc.mergeDown(doc.activeIndex); }); });
    this.deleteLayerBtn.addEventListener("click", function () { self.docAction(function (doc) { doc.removeLayer(doc.activeIndex); }); });
    actions.append(add, dup, up, down, this.mergeBtn, this.deleteLayerBtn);
    head.appendChild(actions);
    this.layerList = el("div", "texture-layers");
    this.layerList.setAttribute("role", "listbox");
    this.layerList.setAttribute("aria-label", "Layers");
    var opacity = el("label", "texture-option texture-layer-opacity");
    opacity.append(el("span", "texture-option-label", "Opacity"));
    this.opacityInput = el("input", "texture-range");
    this.opacityInput.type = "range";
    this.opacityInput.min = "0";
    this.opacityInput.max = "100";
    this.opacityValue = el("span", "texture-option-value");
    this.opacityInput.addEventListener("input", function () {
      if (!self.session) return;
      var doc = self.session.doc;
      if (self.opacityStart == null) self.opacityStart = doc.activeLayer().opacity;
      self.opacityValue.textContent = self.opacityInput.value + "%";
      doc.previewLayerOpacity(doc.activeIndex, parseInt(self.opacityInput.value, 10) / 100);
    });
    this.opacityInput.addEventListener("change", function () {
      if (!self.session) return;
      var doc = self.session.doc;
      var target = parseInt(self.opacityInput.value, 10) / 100;
      // Restore the starting value so the committed step records before → after.
      if (self.opacityStart != null) doc.activeLayer().opacity = self.opacityStart;
      self.opacityStart = null;
      doc.setLayerProps(doc.activeIndex, { opacity: target });
    });
    opacity.append(this.opacityInput, this.opacityValue);
    panel.append(head, this.layerList, opacity);
    return panel;
  };

  /** Pointer-drag helper for the colour picker areas; reports fractions 0..1. */
  proto.dragSlider = function (target, onMove) {
    var self = this;
    var active = false;
    function report(e) {
      var rect = target.getBoundingClientRect();
      onMove(clamp((e.clientX - rect.left) / rect.width, 0, 1), clamp((e.clientY - rect.top) / rect.height, 0, 1));
    }
    target.addEventListener("pointerdown", function (e) {
      if (e.button !== 0) return;
      active = true;
      target.setPointerCapture(e.pointerId);
      report(e);
      e.preventDefault();
    });
    target.addEventListener("pointermove", function (e) { if (active) report(e); });
    var stop = function () {
      if (!active) return;
      active = false;
      self.rememberColor(self.editingColor());
    };
    target.addEventListener("pointerup", stop);
    target.addEventListener("pointercancel", stop);
  };

  // ——— session lifecycle ———

  /**
   * Shows a texture. `session` is { path, doc, baseline: { width, height, data } | null,
   * view?, animation? }; the editor keeps the zoom/pan for that file in session.view.
   */
  proto.open = function (session) {
    var self = this;
    this.commitPending();
    if (this.unsubscribe) this.unsubscribe();
    this.closeDialog(false);
    // Restarted by syncPreviewUi with this texture's frame time.
    this.stopAnimation();
    this.compareBtn.classList.remove("active");
    this.session = session;
    this.selection = null;
    this.interaction = null;
    this.hover = null;
    this.lastPoint = null;
    this.comparing = false;
    this.bufferKey = "";
    this.baselineFor = null;
    this.animFrame = 0;
    this.unsubscribe = session.doc.onChange(function (kind) { self.onDocChange(kind); });
    this.root.classList.remove("hidden");
    this.root.removeAttribute("aria-hidden");
    this.pathEl.textContent = session.path;
    this.hideMessage();
    this.syncBuffers();
    this.syncHeader();
    this.renderLayers();
    this.syncHistoryUi();
    this.syncPreviewUi();
    this.renderSwatches();
    this.measure();
    if (!session.view) {
      session.view = { zoom: 1, ox: 0, oy: 0, fitted: true };
      this.fit();
    } else if (session.view.fitted) {
      this.fit();
    }
    this.requestRender();
    this.renderPreview();
  };

  /** Shows a loading or error message in place of a texture. */
  proto.showPlaceholder = function (path, message) {
    this.commitPending();
    this.closeDialog(false);
    this.stopAnimation();
    if (this.unsubscribe) this.unsubscribe();
    this.unsubscribe = null;
    this.session = null;
    this.root.classList.remove("hidden");
    this.root.removeAttribute("aria-hidden");
    this.pathEl.textContent = path;
    this.metaEl.textContent = "";
    this.saveStateEl.textContent = "";
    this.showMessage(message);
    this.ctx.clearRect(0, 0, this.canvas.width, this.canvas.height);
    this.layerList.innerHTML = "";
    this.imageSwatches.innerHTML = "";
    var pctx = this.previewCanvas.getContext("2d");
    pctx.clearRect(0, 0, this.previewCanvas.width, this.previewCanvas.height);
  };

  proto.close = function () {
    this.commitPending();
    this.closeDialog(false);
    if (this.unsubscribe) this.unsubscribe();
    this.unsubscribe = null;
    this.session = null;
    this.stopAnimation();
    this.root.classList.add("hidden");
    this.root.setAttribute("aria-hidden", "true");
  };

  proto.isOpen = function () {
    return !this.root.classList.contains("hidden");
  };

  proto.currentPath = function () {
    return this.isOpen() ? this.pathEl.textContent || null : null;
  };

  proto.currentSession = function () {
    return this.session;
  };

  /** Finishes any in-progress interaction so the document reflects everything on screen. */
  proto.commitPending = function () {
    if (this.dialog && this.dialog.commitOnSave) this.dialog.commitOnSave();
    if (!this.session) return;
    if (this.interaction) this.finishInteraction(true);
  };

  /** Called by the host with "Unsaved changes", "Saved", etc. */
  proto.setSaveState = function (text, tone) {
    this.saveStateEl.textContent = text || "";
    this.saveStateEl.dataset.tone = tone || "";
  };

  /** The saved version changed (after a successful save or an external reload). */
  proto.setBaseline = function (baseline) {
    if (!this.session) return;
    this.session.baseline = baseline;
    this.baselineFor = null;
    this.syncHeader();
  };

  proto.showMessage = function (text) {
    this.messageEl.textContent = text;
    this.messageEl.classList.remove("hidden");
  };

  proto.hideMessage = function () {
    this.messageEl.classList.add("hidden");
  };

  proto.onDocChange = function (kind) {
    if (kind === "history") {
      this.syncBuffers();
      this.syncHeader();
      this.syncHistoryUi();
      this.scheduleSideRefresh();
      if (this.host.onDocumentChange) this.host.onDocumentChange(this.session);
    } else if (kind === "active") {
      this.renderLayers();
    }
    this.requestRender();
    this.schedulePreview();
  };

  proto.syncHeader = function () {
    if (!this.session) return;
    var doc = this.session.doc;
    var frames = this.animationFrames();
    this.metaEl.textContent = doc.width + "×" + doc.height + (doc.layers.length > 1 ? " · " + doc.layers.length + " layers" : "") +
      (frames > 1 ? " · " + frames + " frames" : "");
    this.revertBtn.disabled = !this.session.baseline;
  };

  proto.syncHistoryUi = function () {
    var doc = this.session && this.session.doc;
    this.undoBtn.disabled = !doc || !doc.canUndo();
    this.redoBtn.disabled = !doc || !doc.canRedo();
    this.undoBtn.title = doc && doc.canUndo() ? "Undo " + doc.undoLabel() + " (Ctrl+Z)" : "Undo (Ctrl+Z)";
    this.redoBtn.title = doc && doc.canRedo() ? "Redo " + doc.redoLabel() + " (Ctrl+Y)" : "Redo (Ctrl+Y)";
  };

  proto.scheduleSideRefresh = function () {
    var self = this;
    clearTimeout(this.sideTimer);
    this.sideTimer = setTimeout(function () {
      self.renderLayers();
      self.renderSwatches();
    }, 120);
  };

  // ——— image buffers ———

  /** Keeps the native-size display canvas in step with the document. */
  proto.syncBuffers = function () {
    if (!this.session) return false;
    var doc = this.session.doc;
    var key = doc.width + "x" + doc.height + "#" + doc.structureVersion;
    if (key !== this.bufferKey) {
      var sizeChanged = !this.compositeBuffer || this.imageCanvas.width !== doc.width || this.imageCanvas.height !== doc.height;
      this.bufferKey = key;
      if (sizeChanged) {
        this.compositeBuffer = new Uint8ClampedArray(doc.width * doc.height * 4);
        this.imageData = new ImageData(this.compositeBuffer, doc.width, doc.height);
        this.imageCanvas = makeCanvas(doc.width, doc.height);
        this.imageCtx = this.imageCanvas.getContext("2d");
        if (this.session.view && this.session.view.fitted) this.fit();
        this.syncPreviewUi();
      }
      doc.takeDamage();
      doc.compositeInto(this.compositeBuffer, 0, 0, doc.width - 1, doc.height - 1);
      this.imageCtx.putImageData(this.imageData, 0, 0);
      return true;
    }
    var damage = doc.takeDamage();
    if (!damage) return false;
    if (damage === "all") damage = { x0: 0, y0: 0, x1: doc.width - 1, y1: doc.height - 1 };
    var x0 = clamp(damage.x0, 0, doc.width - 1), y0 = clamp(damage.y0, 0, doc.height - 1);
    var x1 = clamp(damage.x1, 0, doc.width - 1), y1 = clamp(damage.y1, 0, doc.height - 1);
    doc.compositeInto(this.compositeBuffer, x0, y0, x1, y1);
    this.imageCtx.putImageData(this.imageData, 0, 0, x0, y0, x1 - x0 + 1, y1 - y0 + 1);
    return true;
  };

  proto.baselineImage = function () {
    var baseline = this.session && this.session.baseline;
    if (!baseline) return null;
    if (this.baselineFor !== baseline) {
      var canvas = makeCanvas(baseline.width, baseline.height);
      canvas.getContext("2d").putImageData(new ImageData(new Uint8ClampedArray(baseline.data), baseline.width, baseline.height), 0, 0);
      this.baselineCanvas = canvas;
      this.baselineFor = baseline;
    }
    return this.baselineCanvas;
  };

  /** What the canvas and preview show: the saved version while comparing. */
  proto.displaySource = function () {
    if (this.comparing) {
      var baseline = this.baselineImage();
      if (baseline) return baseline;
    }
    return this.imageCanvas;
  };

  // ——— view ———

  proto.measure = function () {
    var rect = this.stage.getBoundingClientRect();
    var dpr = window.devicePixelRatio || 1;
    this.stageWidth = Math.max(1, rect.width);
    this.stageHeight = Math.max(1, rect.height);
    this.dpr = dpr;
    var w = Math.round(this.stageWidth * dpr);
    var h = Math.round(this.stageHeight * dpr);
    if (this.canvas.width !== w || this.canvas.height !== h) {
      this.canvas.width = w;
      this.canvas.height = h;
    }
  };

  proto.onResize = function () {
    if (!this.isOpen()) return;
    this.measure();
    if (this.session && this.session.view && this.session.view.fitted) this.fit();
    this.requestRender();
    this.renderPreview();
  };

  proto.fit = function () {
    if (!this.session) return;
    var doc = this.session.doc;
    var view = this.session.view;
    var available = Math.min((this.stageWidth - 40) / doc.width, (this.stageHeight - 40) / doc.height);
    var zoom = available >= 1 ? Math.min(64, Math.max(1, Math.floor(available))) : ZOOM_LEVELS.filter(function (z) { return z <= available; }).pop() || ZOOM_LEVELS[0];
    view.zoom = zoom;
    view.ox = Math.round((this.stageWidth - doc.width * zoom) / 2);
    view.oy = Math.round((this.stageHeight - doc.height * zoom) / 2);
    view.fitted = true;
    this.syncZoomUi();
    this.requestRender();
  };

  proto.zoomAt = function (zoom, sx, sy) {
    if (!this.session) return;
    var view = this.session.view;
    zoom = clamp(zoom, ZOOM_LEVELS[0], ZOOM_LEVELS[ZOOM_LEVELS.length - 1]);
    if (zoom === view.zoom) return;
    if (sx == null) { sx = this.stageWidth / 2; sy = this.stageHeight / 2; }
    var ix = (sx - view.ox) / view.zoom;
    var iy = (sy - view.oy) / view.zoom;
    view.zoom = zoom;
    view.ox = Math.round(sx - ix * zoom);
    view.oy = Math.round(sy - iy * zoom);
    view.fitted = false;
    this.syncZoomUi();
    this.requestRender();
  };

  proto.zoomStep = function (direction, sx, sy) {
    if (!this.session) return;
    var current = this.session.view.zoom;
    var next = direction > 0
      ? ZOOM_LEVELS.filter(function (z) { return z > current; })[0]
      : ZOOM_LEVELS.filter(function (z) { return z < current; }).pop();
    if (next) this.zoomAt(next, sx, sy);
  };

  proto.syncZoomUi = function () {
    var zoom = this.session ? this.session.view.zoom : 1;
    this.zoomLabel.textContent = Math.round(zoom * 100) + "%";
  };

  /** Stage (CSS px) → image pixel coordinates. */
  proto.toImage = function (clientX, clientY) {
    var rect = this.stage.getBoundingClientRect();
    var view = this.session.view;
    var fx = (clientX - rect.left - view.ox) / view.zoom;
    var fy = (clientY - rect.top - view.oy) / view.zoom;
    return { x: Math.floor(fx), y: Math.floor(fy), sx: clientX - rect.left, sy: clientY - rect.top };
  };

  proto.inImage = function (point) {
    var doc = this.session.doc;
    return point.x >= 0 && point.y >= 0 && point.x < doc.width && point.y < doc.height;
  };

  // ——— rendering ———

  proto.requestRender = function () {
    var self = this;
    if (this.renderQueued) return;
    this.renderQueued = true;
    requestAnimationFrame(function () {
      self.renderQueued = false;
      self.render();
    });
  };

  proto.checker = function (ctx) {
    if (!this.checkerPattern) {
      var tile = makeCanvas(16, 16);
      var t = tile.getContext("2d");
      t.fillStyle = "#3a3f47";
      t.fillRect(0, 0, 16, 16);
      t.fillStyle = "#2b3038";
      t.fillRect(0, 0, 8, 8);
      t.fillRect(8, 8, 8, 8);
      this.checkerPattern = ctx.createPattern(tile, "repeat");
    }
    return this.checkerPattern;
  };

  proto.render = function () {
    if (!this.session || !this.isOpen()) return;
    if (this.syncBuffers()) this.schedulePreview();
    var ctx = this.ctx;
    var doc = this.session.doc;
    var view = this.session.view;
    var dpr = this.dpr || 1;
    var z = view.zoom * dpr;
    var ox = Math.round(view.ox * dpr);
    var oy = Math.round(view.oy * dpr);
    var iw = Math.round(doc.width * z);
    var ih = Math.round(doc.height * z);

    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.imageSmoothingEnabled = false;
    ctx.fillStyle = "#0d1117";
    ctx.fillRect(0, 0, this.canvas.width, this.canvas.height);

    var pattern = this.checker(ctx);
    if (pattern.setTransform && typeof DOMMatrix === "function") pattern.setTransform(new DOMMatrix().translate(ox, oy));
    ctx.fillStyle = pattern;
    ctx.fillRect(ox, oy, iw, ih);
    var source = this.displaySource();
    ctx.drawImage(source, 0, 0, source.width, source.height, ox, oy, Math.round(source.width * z), Math.round(source.height * z));

    if (this.showGrid && !this.comparing) this.drawGrid(ctx, doc, ox, oy, z);

    ctx.strokeStyle = "rgba(255,255,255,0.35)";
    ctx.lineWidth = 1;
    ctx.strokeRect(ox - 0.5, oy - 0.5, iw + 1, ih + 1);

    if (!this.comparing) {
      this.drawHover(ctx, doc, ox, oy, z);
      this.drawSelection(ctx, ox, oy, z);
    } else {
      ctx.fillStyle = "rgba(13,17,23,0.85)";
      ctx.fillRect(8 * dpr, 8 * dpr, 150 * dpr, 24 * dpr);
      ctx.fillStyle = "#facc15";
      ctx.font = Math.round(12 * dpr) + "px system-ui, sans-serif";
      ctx.fillText("Last saved version", 16 * dpr, 24 * dpr);
    }
  };

  proto.drawGrid = function (ctx, doc, ox, oy, z) {
    var w = this.canvas.width, h = this.canvas.height;
    var x0 = Math.max(0, Math.floor(-ox / z)), x1 = Math.min(doc.width, Math.ceil((w - ox) / z));
    var y0 = Math.max(0, Math.floor(-oy / z)), y1 = Math.min(doc.height, Math.ceil((h - oy) / z));
    var top = oy + y0 * z, bottom = oy + y1 * z, left = ox + x0 * z, right = ox + x1 * z;
    var x, y, p;
    if (z >= 6) {
      ctx.beginPath();
      for (x = x0; x <= x1; x++) { p = Math.round(ox + x * z) + 0.5; ctx.moveTo(p, top); ctx.lineTo(p, bottom); }
      for (y = y0; y <= y1; y++) { p = Math.round(oy + y * z) + 0.5; ctx.moveTo(left, p); ctx.lineTo(right, p); }
      ctx.strokeStyle = "rgba(255,255,255,0.09)";
      ctx.stroke();
    }
    // Every 16 pixels: Minecraft's texture tile size, and the frame edge of 16px animations.
    if ((doc.width > 16 || doc.height > 16) && z >= 1) {
      ctx.beginPath();
      for (x = Math.ceil(x0 / 16) * 16; x <= x1; x += 16) { p = Math.round(ox + x * z) + 0.5; ctx.moveTo(p, top); ctx.lineTo(p, bottom); }
      for (y = Math.ceil(y0 / 16) * 16; y <= y1; y += 16) { p = Math.round(oy + y * z) + 0.5; ctx.moveTo(left, p); ctx.lineTo(right, p); }
      ctx.strokeStyle = "rgba(97,241,255,0.22)";
      ctx.stroke();
    }
  };

  proto.drawHover = function (ctx, doc, ox, oy, z) {
    var hover = this.hover;
    if (!hover || this.interaction && this.interaction.type === "pan") return;
    var tool = this.effectiveTool();
    var cells = [];
    var shape = tool === "line" || tool === "rect";
    if (tool === "pencil" || tool === "brush" || tool === "eraser" || shape && !this.interaction) {
      var self = this;
      Texture.forFootprint(hover.x, hover.y, tool === "rect" ? 1 : this.size, function (x, y) {
        doc.mirrorPoints(x, y, self.mirror).forEach(function (point) { cells.push(point); });
      });
    } else if (!shape && !(this.interaction && this.interaction.type === "move")) {
      cells.push([hover.x, hover.y]);
    }
    ctx.lineWidth = 1;
    cells.forEach(function (cell) {
      if (cell[0] < 0 || cell[1] < 0 || cell[0] >= doc.width || cell[1] >= doc.height) return;
      var x = Math.round(ox + cell[0] * z) + 0.5;
      var y = Math.round(oy + cell[1] * z) + 0.5;
      var s = Math.max(1, Math.round(z) - 1);
      ctx.strokeStyle = "rgba(0,0,0,0.7)";
      ctx.strokeRect(x - 1, y - 1, s + 2, s + 2);
      ctx.strokeStyle = "rgba(255,255,255,0.95)";
      ctx.strokeRect(x, y, s, s);
    });
  };

  proto.drawSelection = function (ctx, ox, oy, z) {
    var sel = this.interaction && this.interaction.type === "select" ? this.interaction.rect : this.selection;
    if (!sel) return;
    var x = Math.round(ox + sel.x * z) + 0.5;
    var y = Math.round(oy + sel.y * z) + 0.5;
    var w = Math.round(sel.w * z) - 1;
    var h = Math.round(sel.h * z) - 1;
    ctx.lineWidth = 1;
    ctx.setLineDash([]);
    ctx.strokeStyle = "rgba(0,0,0,0.85)";
    ctx.strokeRect(x, y, w, h);
    ctx.setLineDash([4, 4]);
    ctx.strokeStyle = "#ffffff";
    ctx.strokeRect(x, y, w, h);
    ctx.setLineDash([]);
  };

  // ——— live preview ———

  proto.schedulePreview = function () {
    var self = this;
    if (this.previewTimer) return;
    var wait = Math.max(0, this.previewDue - Date.now());
    this.previewTimer = setTimeout(function () {
      self.previewTimer = null;
      self.previewDue = Date.now() + 60;
      self.renderPreview();
    }, wait);
  };

  proto.animationFrames = function () {
    if (!this.session) return 1;
    var doc = this.session.doc;
    var anim = this.session.animation;
    var frameHeight = anim && anim.height ? anim.height : doc.width;
    return Texture.stripFrames(doc.width, doc.height, frameHeight);
  };

  proto.syncPreviewUi = function () {
    var frames = this.animationFrames();
    this.previewTabs.anim.classList.toggle("hidden", frames <= 1);
    if (this.previewMode === "anim" && frames <= 1) this.previewMode = "item";
    var self = this;
    Object.keys(this.previewTabs).forEach(function (mode) {
      var on = self.previewMode === mode;
      self.previewTabs[mode].setAttribute("aria-selected", on ? "true" : "false");
      self.previewTabs[mode].classList.toggle("active", on);
    });
    Object.keys(this.previewBgButtons).forEach(function (bg) {
      setPressed(self.previewBgButtons[bg], self.previewBg === bg);
    });
    this.previewBox.dataset.bg = this.previewBg;
    if (this.previewMode === "anim") this.startAnimation();
    else this.stopAnimation();
  };

  proto.startAnimation = function () {
    var self = this;
    if (this.animTimer || !this.session) return;
    var anim = this.session.animation || {};
    var frameTime = Math.max(1, anim.frametime || 1) * 50;
    var tick = function () {
      self.animFrame++;
      self.renderPreview();
      var frames = self.animationSequence();
      var current = frames[self.animFrame % frames.length];
      self.animTimer = setTimeout(tick, Math.max(50, (current && current.time ? current.time * 50 : frameTime)));
    };
    this.animTimer = setTimeout(tick, frameTime);
  };

  proto.stopAnimation = function () {
    clearTimeout(this.animTimer);
    this.animTimer = null;
  };

  /** Frame order from the .mcmeta (if any): [{ index, time }]. */
  proto.animationSequence = function () {
    var count = this.animationFrames();
    var anim = this.session && this.session.animation;
    if (anim && Array.isArray(anim.frames) && anim.frames.length) {
      var list = anim.frames.map(function (frame) {
        return typeof frame === "number" ? { index: frame } : { index: frame.index | 0, time: frame.time };
      }).filter(function (frame) { return frame.index >= 0 && frame.index < count; });
      if (list.length) return list;
    }
    var out = [];
    for (var i = 0; i < count; i++) out.push({ index: i });
    return out;
  };

  proto.renderPreview = function () {
    if (!this.session || !this.isOpen() || !this.imageCanvas) return;
    var box = this.previewBox;
    var width = Math.max(120, Math.floor(box.clientWidth || 220));
    var height = 168;
    var dpr = window.devicePixelRatio || 1;
    var canvas = this.previewCanvas;
    if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
      canvas.width = Math.round(width * dpr);
      canvas.height = Math.round(height * dpr);
      canvas.style.width = width + "px";
      canvas.style.height = height + "px";
    }
    var ctx = canvas.getContext("2d");
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);
    ctx.imageSmoothingEnabled = false;
    var source = this.displaySource();
    var mode = this.previewMode;
    var caption = "";
    if (mode === "tile") caption = this.previewTiled(ctx, source, width, height);
    else if (mode === "block") caption = this.previewBlock(ctx, source, width, height);
    else if (mode === "anim") caption = this.previewAnimation(ctx, source, width, height);
    else caption = this.previewItem(ctx, source, width, height);
    this.previewCaption.textContent = caption;
  };

  function largestScale(sw, sh, maxW, maxH, cap) {
    var scale = Math.min(maxW / sw, maxH / sh);
    if (scale >= 1) scale = Math.min(cap || 64, Math.floor(scale));
    return scale;
  }

  /** Minecraft inventory slot behind the texture, plus 1× for the true in-game size. */
  proto.previewItem = function (ctx, source, width, height) {
    var sw = source.width, sh = source.height;
    var slotScale = largestScale(sw, sh, Math.min(112, width - 70), height - 28, 8);
    var drawW = Math.round(sw * slotScale), drawH = Math.round(sh * slotScale);
    var pad = Math.max(4, Math.round(slotScale * 1));
    var slotW = drawW + pad * 2, slotH = drawH + pad * 2;
    var sx = Math.round((width - slotW - (sw <= 64 ? sw + 16 : 0)) / 2);
    var sy = Math.round((height - slotH) / 2);
    // Inventory slot: dark inner shadow on top/left, light highlight on bottom/right.
    ctx.fillStyle = "#c6c6c6";
    ctx.fillRect(sx - 6, sy - 6, slotW + 12, slotH + 12);
    ctx.fillStyle = "#8b8b8b";
    ctx.fillRect(sx, sy, slotW, slotH);
    ctx.fillStyle = "#373737";
    ctx.fillRect(sx, sy, slotW, 2);
    ctx.fillRect(sx, sy, 2, slotH);
    ctx.fillStyle = "#ffffff";
    ctx.fillRect(sx, sy + slotH - 2, slotW, 2);
    ctx.fillRect(sx + slotW - 2, sy, 2, slotH);
    ctx.drawImage(source, 0, 0, sw, sh, sx + pad, sy + pad, drawW, drawH);
    if (sw <= 64) {
      var tx = sx + slotW + 16;
      var ty = Math.round((height - sh) / 2);
      ctx.drawImage(source, 0, 0, sw, sh, tx, ty, sw, sh);
    }
    return sw <= 64 ? "Slot at " + this.formatScale(slotScale) + " · actual size on the right" : "Fitted at " + this.formatScale(slotScale);
  };

  proto.previewTiled = function (ctx, source, width, height) {
    var sw = source.width, sh = source.height;
    var frame = this.firstFrameHeight(sw, sh);
    var scale = largestScale(sw * 3, frame * 3, width - 8, height - 8, 8);
    var tw = Math.round(sw * scale), th = Math.round(frame * scale);
    var x0 = Math.round((width - tw * 3) / 2), y0 = Math.round((height - th * 3) / 2);
    for (var j = 0; j < 3; j++) {
      for (var i = 0; i < 3; i++) ctx.drawImage(source, 0, 0, sw, frame, x0 + i * tw, y0 + j * th, tw, th);
    }
    return "3×3 at " + this.formatScale(scale) + " – seams show up here";
  };

  proto.firstFrameHeight = function (sw, sh) {
    return this.animationFrames() > 1 ? Math.round(sh / this.animationFrames()) : sh;
  };

  /** Isometric block like Minecraft's inventory icon: top lit, sides shaded. */
  proto.previewBlock = function (ctx, source, width, height) {
    var faces = this.blockFaces(source, source.width, this.firstFrameHeight(source.width, source.height));
    var sw = faces.top.width, sh = faces.top.height;
    var s = Math.min(height / 2 - 6, (width - 16) / (2 * 0.866));
    s = Math.max(16, Math.floor(s));
    var c = 0.866 * s;
    var cx = Math.round(width / 2);
    var top = Math.round((height - 2 * s) / 2);
    ctx.save();
    ctx.setTransform(this.dprScale(c / sw), this.dprScale(0.5 * s / sw), this.dprScale(-c / sh), this.dprScale(0.5 * s / sh), this.dprScale(cx), this.dprScale(top));
    ctx.drawImage(faces.top, 0, 0);
    ctx.setTransform(this.dprScale(c / sw), this.dprScale(0.5 * s / sw), 0, this.dprScale(s / sh), this.dprScale(cx - c), this.dprScale(top + 0.5 * s));
    ctx.drawImage(faces.left, 0, 0);
    ctx.setTransform(this.dprScale(c / sw), this.dprScale(-0.5 * s / sw), 0, this.dprScale(s / sh), this.dprScale(cx), this.dprScale(top + s));
    ctx.drawImage(faces.right, 0, 0);
    ctx.restore();
    return "Shaded like an inventory block icon";
  };

  proto.dprScale = function (value) {
    return value * (window.devicePixelRatio || 1);
  };

  proto.blockFaces = function (source, sw, sh) {
    var scale = Math.min(1, 256 / Math.max(sw, sh));
    var fw = Math.max(1, Math.round(sw * scale)), fh = Math.max(1, Math.round(sh * scale));
    var make = function (shade) {
      var face = makeCanvas(fw, fh);
      var fctx = face.getContext("2d");
      fctx.imageSmoothingEnabled = false;
      fctx.drawImage(source, 0, 0, sw, sh, 0, 0, fw, fh);
      if (shade > 0) {
        fctx.globalCompositeOperation = "source-atop";
        fctx.fillStyle = "rgba(0,0,0," + shade + ")";
        fctx.fillRect(0, 0, fw, fh);
      }
      return face;
    };
    return { top: make(0), left: make(0.2), right: make(0.4) };
  };

  proto.previewAnimation = function (ctx, source, width, height) {
    var frames = this.animationSequence();
    var count = this.animationFrames();
    var sw = source.width;
    var fh = Math.round(source.height / count);
    var current = frames[this.animFrame % frames.length];
    var scale = largestScale(sw, fh, width - 16, height - 16, 8);
    var dw = Math.round(sw * scale), dh = Math.round(fh * scale);
    ctx.drawImage(source, 0, current.index * fh, sw, fh, Math.round((width - dw) / 2), Math.round((height - dh) / 2), dw, dh);
    var anim = this.session.animation;
    var ticks = anim && anim.frametime ? anim.frametime : 1;
    return "Frame " + (current.index + 1) + "/" + count + " · " + ticks + " tick" + (ticks === 1 ? "" : "s") + " per frame" + (anim ? " (from .mcmeta)" : "");
  };

  proto.formatScale = function (scale) {
    return scale >= 1 ? scale + "×" : Math.round(scale * 100) + "%";
  };

  // ——— tools and colours ———

  proto.setTool = function (id) {
    if (!TOOLS.some(function (t) { return t.id === id; })) return;
    if (this.interaction) this.finishInteraction(true);
    this.tool = id;
    this.savePrefs();
    this.syncToolUi();
    this.requestRender();
  };

  proto.effectiveTool = function () {
    if (this.altDown && (STAMP_TOOLS[this.tool] || this.tool === "fill")) return "eyedropper";
    return this.tool;
  };

  proto.syncToolUi = function () {
    var self = this;
    Object.keys(this.toolButtons).forEach(function (id) {
      setPressed(self.toolButtons[id], id === self.tool);
    });
    var tool = this.tool;
    this.sizeGroup.classList.toggle("hidden", !STAMP_TOOLS[tool]);
    this.mirrorXBtn.classList.toggle("hidden", !STAMP_TOOLS[tool]);
    this.mirrorYBtn.classList.toggle("hidden", !STAMP_TOOLS[tool]);
    this.noiseGroup.classList.toggle("hidden", tool !== "brush");
    this.contiguousBtn.classList.toggle("hidden", tool !== "fill");
    this.filledBtn.classList.toggle("hidden", tool !== "rect");
    this.sizeInput.value = String(this.size);
    this.noiseInput.value = String(Math.round(this.variation * 100));
    this.noiseValue.textContent = Math.round(this.variation * 100) + "%";
    setPressed(this.mirrorXBtn, this.mirror.x);
    setPressed(this.mirrorYBtn, this.mirror.y);
    setPressed(this.contiguousBtn, this.contiguous);
    setPressed(this.filledBtn, this.rectFilled);
    setPressed(this.gridBtn, this.showGrid);
    var info = TOOLS.filter(function (t) { return t.id === tool; })[0];
    this.statusHint.textContent = info ? info.hint : "";
    this.stage.dataset.tool = tool;
  };

  proto.setSize = function (value, keepInput) {
    this.size = clamp(value | 0 || 1, 1, 16);
    if (!keepInput) this.sizeInput.value = String(this.size);
    this.savePrefs();
    this.requestRender();
  };

  proto.savePrefs = function () {
    writeJson(PREFS_KEY, {
      tool: this.tool,
      primary: Texture.toHex(this.primary, true),
      secondary: Texture.toHex(this.secondary, true),
      size: this.size,
      variation: this.variation,
      contiguous: this.contiguous,
      rectFilled: this.rectFilled,
      mirror: this.mirror,
      grid: this.showGrid,
      previewMode: this.previewMode,
      previewBg: this.previewBg
    });
  };

  proto.editingColor = function () {
    return this.editingSecondary ? this.secondary : this.primary;
  };

  proto.hsvFromColor = function (color, previous) {
    var hsv = Texture.rgbToHsv(color[0], color[1], color[2]);
    // Greys have no hue and black has no saturation: keep the old ones so the picker does not jump.
    if (hsv[1] === 0 && previous) hsv[0] = previous[0];
    if (hsv[2] === 0 && previous) { hsv[0] = previous[0]; hsv[1] = previous[1]; }
    return hsv;
  };

  /** Sets the colour being edited in the picker (primary unless the secondary swatch was chosen). */
  proto.setEditingColor = function (color, updateHsv, fromHex) {
    if (this.editingSecondary) this.secondary = color.slice();
    else this.primary = color.slice();
    if (updateHsv) this.hsv = this.hsvFromColor(color, this.hsv);
    this.savePrefs();
    this.syncColorUi(fromHex);
  };

  proto.applyHsv = function () {
    var rgb = Texture.hsvToRgb(this.hsv[0], this.hsv[1], this.hsv[2]);
    var alpha = this.editingColor()[3];
    // Picking a hue for a transparent colour would otherwise stay invisible.
    if (alpha === 0) alpha = 255;
    this.setEditingColor([rgb[0], rgb[1], rgb[2], alpha], false);
  };

  proto.setColor = function (color, secondary) {
    if (secondary) this.secondary = color.slice();
    else this.primary = color.slice();
    if (!!secondary === !!this.editingSecondary) this.hsv = this.hsvFromColor(color, this.hsv);
    this.savePrefs();
    this.syncColorUi();
  };

  proto.swapColors = function () {
    var primary = this.primary;
    this.primary = this.secondary;
    this.secondary = primary;
    this.hsv = this.hsvFromColor(this.editingColor(), this.hsv);
    this.savePrefs();
    this.syncColorUi();
  };

  proto.syncColorUi = function (fromHex) {
    var color = this.editingColor();
    this.primarySwatch.style.setProperty("--swatch", colorCss(this.primary));
    this.secondarySwatch.style.setProperty("--swatch", colorCss(this.secondary));
    this.primarySwatch.classList.toggle("editing", !this.editingSecondary);
    this.secondarySwatch.classList.toggle("editing", !!this.editingSecondary);
    this.primarySwatch.title = "Primary colour " + Texture.toHex(this.primary) + " (left click)";
    this.secondarySwatch.title = "Secondary colour " + (this.secondary[3] === 0 ? "transparent" : Texture.toHex(this.secondary)) + " (right click) – click to edit";
    this.colorTitle.textContent = this.editingSecondary ? "Secondary colour" : "Primary colour";
    var hue = this.hsv[0];
    var hueRgb = Texture.hsvToRgb(hue, 1, 1);
    this.svBox.style.setProperty("--hue", "rgb(" + hueRgb.join(",") + ")");
    this.svCursor.style.left = (this.hsv[1] * 100) + "%";
    this.svCursor.style.top = ((1 - this.hsv[2]) * 100) + "%";
    this.hueThumb.style.left = (hue * 100) + "%";
    this.alphaFill.style.setProperty("--opaque", "rgb(" + color[0] + "," + color[1] + "," + color[2] + ")");
    this.alphaThumb.style.left = (color[3] / 255 * 100) + "%";
    this.alphaLabel.textContent = Math.round(color[3] / 255 * 100) + "%";
    if (!fromHex && document.activeElement !== this.hexInput) this.hexInput.value = Texture.toHex(color);
  };

  proto.rememberColor = function (color) {
    if (!color || color[3] === 0) return;
    this.recent = [color.slice()].concat(this.recent.filter(function (c) { return !sameColor(c, color); })).slice(0, 16);
    writeJson(RECENT_KEY, this.recent.map(function (c) { return Texture.toHex(c, true); }));
    this.renderSwatchGrid(this.recentSwatches, this.recent, "No colours used yet");
  };

  proto.renderSwatches = function () {
    var colors = this.session && this.compositeBuffer ? Texture.collectColors(this.compositeBuffer, 48) : [];
    this.renderSwatchGrid(this.imageSwatches, colors, this.session ? "Fully transparent" : "");
    this.renderSwatchGrid(this.recentSwatches, this.recent, "No colours used yet");
    if (!this.baseSwatches.childElementCount) {
      this.renderSwatchGrid(this.baseSwatches, BASE_PALETTE.map(Texture.parseHex), "");
    }
  };

  proto.renderSwatchGrid = function (grid, colors, emptyText) {
    var self = this;
    grid.innerHTML = "";
    if (!colors.length) {
      if (emptyText) grid.appendChild(el("span", "texture-swatch-empty", emptyText));
      return;
    }
    colors.forEach(function (color) {
      var swatch = self.button("texture-swatch", "", null);
      var hex = color[3] === 0 ? "transparent" : Texture.toHex(color);
      swatch.title = hex;
      swatch.setAttribute("aria-label", hex);
      swatch.style.setProperty("--swatch", colorCss(color));
      if (color[3] === 0) swatch.classList.add("texture-swatch-clear");
      swatch.addEventListener("click", function () { self.setColor(color, false); });
      swatch.addEventListener("contextmenu", function (e) {
        e.preventDefault();
        self.setColor(color, true);
      });
      grid.appendChild(swatch);
    });
  };

  proto.renderLayers = function () {
    var self = this;
    var list = this.layerList;
    list.innerHTML = "";
    if (!this.session) return;
    var doc = this.session.doc;
    for (var i = doc.layers.length - 1; i >= 0; i--) {
      (function (index) {
        var layer = doc.layers[index];
        var row = el("div", "texture-layer" + (index === doc.activeIndex ? " active" : ""));
        row.setAttribute("role", "option");
        row.setAttribute("aria-selected", index === doc.activeIndex ? "true" : "false");
        var eye = self.button("texture-layer-eye", layer.visible ? "●" : "○", layer.visible ? "Hide layer" : "Show layer");
        eye.setAttribute("aria-pressed", layer.visible ? "true" : "false");
        eye.addEventListener("click", function (e) {
          e.stopPropagation();
          doc.setLayerProps(index, { visible: !layer.visible });
        });
        var thumb = self.layerThumbnail(layer, doc);
        var name = el("span", "texture-layer-name", layer.name + (layer.opacity < 1 ? " · " + Math.round(layer.opacity * 100) + "%" : ""));
        name.title = "Double-click to rename";
        name.addEventListener("dblclick", function (e) {
          e.stopPropagation();
          self.renameLayerInline(name, index);
        });
        row.addEventListener("click", function () { doc.setActiveIndex(index); });
        row.append(eye, thumb, name);
        list.appendChild(row);
      })(i);
    }
    var active = doc.activeLayer();
    this.opacityInput.value = String(Math.round(active.opacity * 100));
    this.opacityValue.textContent = Math.round(active.opacity * 100) + "%";
    this.mergeBtn.disabled = doc.activeIndex === 0 || !active.visible;
    this.deleteLayerBtn.disabled = doc.layers.length <= 1;
  };

  proto.layerThumbnail = function (layer, doc) {
    if (!this.thumbScratch || this.thumbScratch.width !== doc.width || this.thumbScratch.height !== doc.height) {
      this.thumbScratch = makeCanvas(doc.width, doc.height);
    }
    this.thumbScratch.getContext("2d").putImageData(new ImageData(layer.data, doc.width, doc.height), 0, 0);
    var scale = Math.min(28 / doc.width, 28 / doc.height);
    var w = Math.max(1, Math.round(doc.width * scale)), h = Math.max(1, Math.round(doc.height * scale));
    var thumb = makeCanvas(w, h);
    thumb.className = "texture-layer-thumb";
    var ctx = thumb.getContext("2d");
    ctx.imageSmoothingEnabled = false;
    ctx.drawImage(this.thumbScratch, 0, 0, w, h);
    return thumb;
  };

  proto.renameLayerInline = function (nameEl, index) {
    var doc = this.session.doc;
    var input = el("input", "texture-layer-rename");
    input.value = doc.layers[index].name;
    nameEl.replaceWith(input);
    input.focus();
    input.select();
    var done = false;
    var finish = function (commit) {
      if (done) return;
      done = true;
      if (commit) doc.renameLayer(index, input.value);
      else doc.emit("active");
    };
    input.addEventListener("keydown", function (e) {
      if (e.key === "Enter") finish(true);
      else if (e.key === "Escape") { e.stopPropagation(); finish(false); }
    });
    input.addEventListener("blur", function () { finish(true); });
  };

  // ——— document actions ———

  proto.docAction = function (fn) {
    if (!this.session) return;
    this.commitPending();
    this.closeDialog(false);
    this.selection = null;
    fn(this.session.doc);
    this.requestRender();
  };

  proto.undo = function () {
    if (!this.session || this.interaction) return;
    this.session.doc.undo();
    this.clampSelection();
  };

  proto.redo = function () {
    if (!this.session || this.interaction) return;
    this.session.doc.redo();
    this.clampSelection();
  };

  proto.revert = function () {
    var baseline = this.session && this.session.baseline;
    if (!baseline) return;
    this.docAction(function (doc) { doc.replacePixels("Revert to saved", baseline.width, baseline.height, baseline.data); });
    if (this.host.toast) this.host.toast("Reverted to the last saved version. Undo (Ctrl+Z) brings your edits back.");
  };

  proto.clampSelection = function () {
    if (!this.selection || !this.session) return;
    var doc = this.session.doc;
    var x0 = clamp(this.selection.x, 0, doc.width), y0 = clamp(this.selection.y, 0, doc.height);
    var x1 = clamp(this.selection.x + this.selection.w, 0, doc.width), y1 = clamp(this.selection.y + this.selection.h, 0, doc.height);
    this.selection = x1 > x0 && y1 > y0 ? { x: x0, y: y0, w: x1 - x0, h: y1 - y0 } : null;
  };

  // ——— pointer interaction ———

  proto.bindStage = function () {
    var self = this;
    var stage = this.stage;
    stage.addEventListener("pointerdown", function (e) { self.onPointerDown(e); });
    stage.addEventListener("pointermove", function (e) { self.onPointerMove(e); });
    stage.addEventListener("pointerup", function (e) { self.onPointerUp(e); });
    stage.addEventListener("pointercancel", function () { if (self.interaction) self.finishInteraction(self.interaction.type === "draw"); });
    stage.addEventListener("pointerleave", function () {
      if (self.interaction) return;
      self.hover = null;
      self.statusPos.textContent = "–";
      self.statusColor.textContent = "";
      self.requestRender();
    });
    stage.addEventListener("wheel", function (e) {
      if (!self.session) return;
      e.preventDefault();
      var rect = stage.getBoundingClientRect();
      if (e.deltaY !== 0) self.zoomStep(e.deltaY < 0 ? 1 : -1, e.clientX - rect.left, e.clientY - rect.top);
    }, { passive: false });
    stage.addEventListener("contextmenu", function (e) { e.preventDefault(); });
    stage.addEventListener("dblclick", function (e) { e.preventDefault(); });
  };

  proto.bindCompare = function () {
    var self = this;
    var start = function (e) {
      if (e.button !== undefined && e.button !== 0) return;
      self.setComparing(true);
    };
    var stop = function () { self.setComparing(false); };
    this.compareBtn.addEventListener("pointerdown", start);
    this.compareBtn.addEventListener("pointerup", stop);
    this.compareBtn.addEventListener("pointerleave", stop);
    this.compareBtn.addEventListener("keydown", function (e) { if (e.key === " " || e.key === "Enter") self.setComparing(true); });
    this.compareBtn.addEventListener("keyup", stop);
    this.compareBtn.addEventListener("blur", stop);
  };

  proto.setComparing = function (on) {
    if (on && !(this.session && this.session.baseline)) {
      if (this.host.toast && on) this.host.toast("This texture has not been saved yet, so there is nothing to compare with.");
      on = false;
    }
    if (this.comparing === on) return;
    this.comparing = on;
    this.compareBtn.classList.toggle("active", on);
    this.requestRender();
    this.renderPreview();
  };

  proto.updateHover = function (point) {
    if (!this.session) return;
    var inside = this.inImage(point);
    this.hover = inside ? { x: point.x, y: point.y } : null;
    if (inside) {
      var color = this.session.doc.compositePixel(point.x, point.y);
      this.statusPos.textContent = point.x + ", " + point.y;
      this.statusColor.textContent = color[3] === 0 ? "transparent" : Texture.toHex(color);
      this.statusColor.style.setProperty("--swatch", colorCss(color));
    } else {
      this.statusPos.textContent = "–";
      this.statusColor.textContent = "";
    }
  };

  proto.paintFor = function (tool, secondary) {
    var color = tool === "eraser" ? TRANSPARENT : secondary ? this.secondary : this.primary;
    return {
      color: color.slice(),
      size: this.size,
      mirror: { x: this.mirror.x, y: this.mirror.y },
      variation: tool === "brush" ? this.variation : 0
    };
  };

  proto.onPointerDown = function (e) {
    if (!this.session || this.dialog && this.dialog.blocksCanvas) return;
    this.stage.focus({ preventScroll: true });
    if (this.interaction) return;
    var point = this.toImage(e.clientX, e.clientY);
    var doc = this.session.doc;
    var view = this.session.view;

    if (e.button === 1 || this.spaceDown && e.button === 0) {
      e.preventDefault();
      this.interaction = { type: "pan", pointerId: e.pointerId, startX: e.clientX, startY: e.clientY, ox: view.ox, oy: view.oy };
      this.stage.setPointerCapture(e.pointerId);
      this.stage.classList.add("panning");
      return;
    }
    if (e.button !== 0 && e.button !== 2) return;
    e.preventDefault();
    var secondary = e.button === 2;
    var tool = e.altKey && (STAMP_TOOLS[this.tool] || this.tool === "fill") ? "eyedropper" : this.tool;
    this.stage.setPointerCapture(e.pointerId);

    if (tool === "pencil" || tool === "brush" || tool === "eraser") {
      var paint = this.paintFor(tool, secondary);
      doc.beginChange(tool === "eraser" ? "Erase" : tool === "brush" ? "Brush" : "Pencil");
      if (e.shiftKey && this.lastPoint) doc.strokeLine(this.lastPoint.x, this.lastPoint.y, point.x, point.y, paint);
      else doc.stamp(point.x, point.y, paint);
      this.interaction = { type: "draw", pointerId: e.pointerId, paint: paint, last: point };
    } else if (tool === "fill") {
      if (this.inImage(point)) {
        var color = secondary ? this.secondary : this.primary;
        doc.beginChange("Fill");
        doc.fill(point.x, point.y, color, this.contiguous);
        doc.endChange();
        this.rememberColor(color);
      }
    } else if (tool === "eyedropper") {
      this.pick(point, secondary);
      this.interaction = { type: "pick", pointerId: e.pointerId, secondary: secondary };
    } else if (tool === "line" || tool === "rect") {
      this.interaction = { type: tool, pointerId: e.pointerId, start: point, end: point, paint: this.paintFor(tool, secondary) };
      this.previewShape();
    } else if (tool === "select") {
      if (this.selection && this.insideSelection(point)) {
        this.interaction = { type: "move", pointerId: e.pointerId, start: point, dx: 0, dy: 0, copy: e.altKey, rect: this.selection,
          block: doc.readRegion(doc.activeIndex, this.selection.x, this.selection.y, this.selection.w, this.selection.h) };
      } else {
        var start = this.clampPoint(point);
        this.selection = null;
        this.interaction = { type: "select", pointerId: e.pointerId, start: start, rect: { x: start.x, y: start.y, w: 1, h: 1 }, moved: false };
      }
    }
    this.requestRender();
  };

  proto.onPointerMove = function (e) {
    if (!this.session) return;
    var point = this.toImage(e.clientX, e.clientY);
    var interaction = this.interaction;
    if (!interaction || interaction.type !== "pan") this.updateHover(point);
    if (!interaction) {
      this.requestRender();
      return;
    }
    if (interaction.pointerId !== e.pointerId) return;
    var doc = this.session.doc;
    var view = this.session.view;
    switch (interaction.type) {
      case "pan":
        view.ox = interaction.ox + (e.clientX - interaction.startX);
        view.oy = interaction.oy + (e.clientY - interaction.startY);
        view.fitted = false;
        break;
      case "draw":
        var events = typeof e.getCoalescedEvents === "function" ? e.getCoalescedEvents() : [];
        if (!events.length) events = [e];
        for (var i = 0; i < events.length; i++) {
          var p = this.toImage(events[i].clientX, events[i].clientY);
          if (p.x === interaction.last.x && p.y === interaction.last.y) continue;
          doc.strokeLine(interaction.last.x, interaction.last.y, p.x, p.y, interaction.paint);
          interaction.last = p;
        }
        break;
      case "pick":
        this.pick(point, interaction.secondary);
        break;
      case "line":
      case "rect":
        interaction.end = e.shiftKey ? this.constrain(interaction, point) : point;
        this.previewShape();
        break;
      case "select":
        var end = this.clampPoint(point);
        interaction.moved = interaction.moved || end.x !== interaction.start.x || end.y !== interaction.start.y;
        interaction.rect = {
          x: Math.min(interaction.start.x, end.x),
          y: Math.min(interaction.start.y, end.y),
          w: Math.abs(end.x - interaction.start.x) + 1,
          h: Math.abs(end.y - interaction.start.y) + 1
        };
        break;
      case "move":
        var dx = point.x - interaction.start.x;
        var dy = point.y - interaction.start.y;
        if (dx !== interaction.dx || dy !== interaction.dy) {
          interaction.dx = dx;
          interaction.dy = dy;
          this.previewMove(interaction);
        }
        break;
    }
    this.requestRender();
  };

  proto.onPointerUp = function (e) {
    if (!this.interaction || this.interaction.pointerId !== e.pointerId) return;
    this.finishInteraction(true);
    var point = this.toImage(e.clientX, e.clientY);
    this.updateHover(point);
    this.requestRender();
  };

  /** Ends the current drag; `commit` false throws away a pending line/rect/move. */
  proto.finishInteraction = function (commit) {
    var interaction = this.interaction;
    this.interaction = null;
    this.stage.classList.remove("panning");
    if (!interaction || !this.session) return;
    try { this.stage.releasePointerCapture(interaction.pointerId); } catch (err) { /* already released */ }
    var doc = this.session.doc;
    switch (interaction.type) {
      case "draw":
        doc.endChange();
        this.lastPoint = interaction.last;
        this.rememberColor(interaction.paint.color);
        break;
      case "line":
      case "rect":
        if (commit) {
          doc.endChange();
          this.lastPoint = interaction.end;
          this.rememberColor(interaction.paint.color);
        } else {
          doc.cancelChange();
        }
        break;
      case "select":
        this.selection = interaction.moved ? interaction.rect : null;
        break;
      case "move":
        if (commit && (interaction.dx || interaction.dy)) {
          doc.endChange();
          this.selection = { x: interaction.rect.x + interaction.dx, y: interaction.rect.y + interaction.dy, w: interaction.rect.w, h: interaction.rect.h };
          this.clampSelection();
        } else {
          doc.cancelChange();
        }
        break;
    }
    this.requestRender();
  };

  /** Lines and rectangles are drawn for real while dragging (then reverted on each move) so the preview is exact. */
  proto.previewShape = function () {
    var interaction = this.interaction;
    var doc = this.session.doc;
    doc.cancelChange();
    doc.beginChange(interaction.type === "line" ? "Line" : "Rectangle");
    if (interaction.type === "line") {
      doc.strokeLine(interaction.start.x, interaction.start.y, interaction.end.x, interaction.end.y, interaction.paint);
    } else {
      doc.rect(interaction.start.x, interaction.start.y, interaction.end.x, interaction.end.y, interaction.paint, this.rectFilled);
    }
  };

  proto.previewMove = function (interaction) {
    var doc = this.session.doc;
    var r = interaction.rect;
    doc.cancelChange();
    doc.beginChange(interaction.copy ? "Copy selection" : "Move selection");
    if (!interaction.copy) doc.clearRegion(r.x, r.y, r.w, r.h);
    doc.writeRegion(r.x + interaction.dx, r.y + interaction.dy, r.w, r.h, interaction.block);
  };

  proto.constrain = function (interaction, point) {
    if (interaction.type === "line") {
      var end = Texture.constrainLine(interaction.start.x, interaction.start.y, point.x, point.y);
      return { x: end[0], y: end[1] };
    }
    var dx = point.x - interaction.start.x, dy = point.y - interaction.start.y;
    var d = Math.max(Math.abs(dx), Math.abs(dy));
    return { x: interaction.start.x + (dx < 0 ? -d : d), y: interaction.start.y + (dy < 0 ? -d : d) };
  };

  proto.clampPoint = function (point) {
    var doc = this.session.doc;
    return { x: clamp(point.x, 0, doc.width - 1), y: clamp(point.y, 0, doc.height - 1) };
  };

  proto.insideSelection = function (point) {
    var s = this.selection;
    return s && point.x >= s.x && point.y >= s.y && point.x < s.x + s.w && point.y < s.y + s.h;
  };

  proto.pick = function (point, secondary) {
    if (!this.inImage(point)) return;
    var color = this.session.doc.compositePixel(point.x, point.y);
    this.setColor(color, secondary);
  };

  // ——— selection commands ———

  proto.moveSelectionBy = function (dx, dy) {
    var sel = this.selection;
    if (!sel) return;
    var doc = this.session.doc;
    var block = doc.readRegion(doc.activeIndex, sel.x, sel.y, sel.w, sel.h);
    doc.beginChange("Move selection");
    doc.clearRegion(sel.x, sel.y, sel.w, sel.h);
    doc.writeRegion(sel.x + dx, sel.y + dy, sel.w, sel.h, block);
    doc.endChange();
    this.selection = { x: sel.x + dx, y: sel.y + dy, w: sel.w, h: sel.h };
    this.clampSelection();
    this.requestRender();
  };

  proto.copySelection = function (cut) {
    var sel = this.selection;
    if (!sel) return false;
    var doc = this.session.doc;
    this.clipboard = { x: sel.x, y: sel.y, w: sel.w, h: sel.h, data: doc.readRegion(doc.activeIndex, sel.x, sel.y, sel.w, sel.h) };
    if (cut) {
      doc.beginChange("Cut");
      doc.clearRegion(sel.x, sel.y, sel.w, sel.h);
      doc.endChange();
    }
    if (this.host.toast) this.host.toast((cut ? "Cut " : "Copied ") + sel.w + "×" + sel.h + " pixels.");
    return true;
  };

  /** Pastes a block (internal clipboard or a pasted image) and selects it so it can be dragged into place. */
  proto.pasteBlock = function (block) {
    if (!this.session || !block) return;
    var doc = this.session.doc;
    var x = block.x != null && block.x + block.w <= doc.width ? block.x : 0;
    var y = block.y != null && block.y + block.h <= doc.height ? block.y : 0;
    if (this.selection) { x = this.selection.x; y = this.selection.y; }
    doc.beginChange("Paste");
    doc.writeRegion(x, y, block.w, block.h, block.data);
    doc.endChange();
    this.setTool("select");
    this.selection = { x: x, y: y, w: block.w, h: block.h };
    this.clampSelection();
    this.requestRender();
    if ((block.w > doc.width || block.h > doc.height) && this.host.toast) {
      this.host.toast("The pasted image is " + block.w + "×" + block.h + " and was cropped to this " + doc.width + "×" + doc.height + " texture.");
    }
  };

  /** Clipboard images (screenshots, copied textures) arrive as files on the paste event. */
  proto.handlePaste = function (e) {
    if (!this.session || !this.isOpen() || isTextInput(e.target)) return false;
    var items = e.clipboardData ? Array.prototype.slice.call(e.clipboardData.items || []) : [];
    var image = items.filter(function (item) { return item.kind === "file" && /^image\//.test(item.type); })[0];
    var self = this;
    if (image && typeof createImageBitmap === "function") {
      e.preventDefault();
      createImageBitmap(image.getAsFile()).then(function (bitmap) {
        var canvas = makeCanvas(bitmap.width, bitmap.height);
        var ctx = canvas.getContext("2d");
        ctx.drawImage(bitmap, 0, 0);
        var data = ctx.getImageData(0, 0, bitmap.width, bitmap.height).data;
        self.pasteBlock({ w: bitmap.width, h: bitmap.height, data: data });
      }).catch(function () {
        if (self.host.toast) self.host.toast("Could not read the pasted image.");
      });
      return true;
    }
    if (this.clipboard) {
      e.preventDefault();
      this.pasteBlock(this.clipboard);
      return true;
    }
    return false;
  };

  // ——— dialogs ———

  proto.closeDialog = function (apply) {
    var dialog = this.dialog;
    if (!dialog) return;
    this.dialog = null;
    if (dialog.onClose) dialog.onClose(apply);
    this.dialogHost.classList.add("hidden");
    this.dialogHost.innerHTML = "";
  };

  proto.openDialog = function (title, build) {
    var self = this;
    this.commitPending();
    this.closeDialog(false);
    var host = this.dialogHost;
    host.innerHTML = "";
    var box = el("div", "texture-dialog-box");
    box.appendChild(el("h3", "texture-panel-title", title));
    var dialog = { box: box };
    var actions = el("div", "texture-dialog-actions");
    var cancel = this.button("editor-tool-btn", "Cancel");
    var apply = this.button("editor-tool-btn texture-apply", "Apply");
    cancel.addEventListener("click", function () { self.closeDialog(false); });
    apply.addEventListener("click", function () { self.closeDialog(true); });
    build(box, dialog);
    actions.append(cancel, apply);
    box.appendChild(actions);
    host.appendChild(box);
    host.classList.remove("hidden");
    host.setAttribute("aria-label", title);
    this.dialog = dialog;
    var first = box.querySelector("input");
    if (first) first.focus();
    box.addEventListener("keydown", function (e) {
      if (e.key === "Enter" && e.target.tagName === "INPUT" && e.target.type !== "range") { e.preventDefault(); self.closeDialog(true); }
      if (e.key === "Escape") { e.preventDefault(); e.stopPropagation(); self.closeDialog(false); }
    });
    return dialog;
  };

  function numberField(label, value, min, max) {
    var wrap = el("label", "texture-field");
    wrap.appendChild(el("span", "texture-option-label", label));
    var input = el("input", "texture-number");
    input.type = "number";
    input.min = String(min);
    input.max = String(max);
    input.value = String(value);
    wrap.appendChild(input);
    return { wrap: wrap, input: input };
  }

  proto.openResizeDialog = function () {
    if (!this.session) return;
    var self = this;
    var doc = this.session.doc;
    this.openDialog("Resize", function (box, dialog) {
      var modes = el("div", "texture-segmented");
      var scaleBtn = self.button("texture-toggle", "Scale image", "Stretch the pixels (nearest neighbour)");
      var canvasBtn = self.button("texture-toggle", "Resize canvas", "Add or crop transparent space");
      modes.append(scaleBtn, canvasBtn);
      var width = numberField("Width", doc.width, 1, 4096);
      var height = numberField("Height", doc.height, 1, 4096);
      var lock = self.toggle("Keep ratio", "Keep the aspect ratio", function () {});
      setPressed(lock, true);
      var size = el("div", "texture-field-row");
      size.append(width.wrap, height.wrap, lock);
      var anchorWrap = el("div", "texture-anchor-wrap");
      anchorWrap.appendChild(el("span", "texture-option-label", "Anchor"));
      var anchor = el("div", "texture-anchor");
      var anchorValue = [0.5, 0.5];
      var cells = [];
      [0, 0.5, 1].forEach(function (ay) {
        [0, 0.5, 1].forEach(function (ax) {
          var cell = self.button("texture-anchor-cell", "", "Anchor " + (ay === 0 ? "top" : ay === 1 ? "bottom" : "middle") + " " + (ax === 0 ? "left" : ax === 1 ? "right" : "centre"));
          cell.addEventListener("click", function () {
            anchorValue = [ax, ay];
            cells.forEach(function (c) { setPressed(c.btn, c.ax === ax && c.ay === ay); });
          });
          setPressed(cell, ax === 0.5 && ay === 0.5);
          cells.push({ btn: cell, ax: ax, ay: ay });
          anchor.appendChild(cell);
        });
      });
      anchorWrap.appendChild(anchor);
      var presets = el("div", "texture-presets");
      [16, 32, 64, 128].forEach(function (n) {
        var btn = self.button("texture-action", n + "×" + n, null);
        btn.addEventListener("click", function () {
          width.input.value = String(n);
          height.input.value = String(n);
        });
        presets.appendChild(btn);
      });
      var mode = "scale";
      var setMode = function (next) {
        mode = next;
        setPressed(scaleBtn, mode === "scale");
        setPressed(canvasBtn, mode === "canvas");
        anchorWrap.classList.toggle("hidden", mode !== "canvas");
      };
      scaleBtn.addEventListener("click", function () { setMode("scale"); });
      canvasBtn.addEventListener("click", function () { setMode("canvas"); });
      setMode("scale");
      var ratio = doc.width / doc.height;
      width.input.addEventListener("input", function () {
        if (lock.getAttribute("aria-pressed") === "true") height.input.value = String(Math.max(1, Math.round((parseInt(width.input.value, 10) || 1) / ratio)));
      });
      height.input.addEventListener("input", function () {
        if (lock.getAttribute("aria-pressed") === "true") width.input.value = String(Math.max(1, Math.round((parseInt(height.input.value, 10) || 1) * ratio)));
      });
      box.append(modes, presets, size, anchorWrap);
      dialog.onClose = function (apply) {
        if (!apply || !self.session) return;
        var w = clamp(parseInt(width.input.value, 10) || doc.width, 1, 4096);
        var h = clamp(parseInt(height.input.value, 10) || doc.height, 1, 4096);
        if (w * h > 4096 * 4096) return;
        if (w === doc.width && h === doc.height) return;
        self.selection = null;
        if (mode === "scale") doc.scaleImage(w, h);
        else doc.resizeCanvas(w, h, anchorValue[0], anchorValue[1]);
        self.fit();
      };
    });
  };

  proto.openAdjustDialog = function () {
    if (!this.session) return;
    var self = this;
    var doc = this.session.doc;
    var rect = this.selection;
    this.openDialog(rect ? "Adjust colours (selection)" : "Adjust colours (" + doc.activeLayer().name + ")", function (box, dialog) {
      var values = { hue: 0, saturation: 0, lightness: 0 };
      var apply = function () {
        doc.cancelChange();
        if (!values.hue && !values.saturation && !values.lightness) return;
        doc.beginChange("Adjust colours");
        doc.adjustColors(values, rect);
      };
      [["hue", "Hue", -180, 180, "°"], ["saturation", "Saturation", -100, 100, "%"], ["lightness", "Lightness", -100, 100, "%"]].forEach(function (spec) {
        var row = el("label", "texture-adjust-row");
        row.appendChild(el("span", "texture-option-label", spec[1]));
        var input = el("input", "texture-range");
        input.type = "range";
        input.min = String(spec[2]);
        input.max = String(spec[3]);
        input.value = "0";
        var value = el("span", "texture-option-value", "0" + spec[4]);
        input.addEventListener("input", function () {
          values[spec[0]] = parseInt(input.value, 10);
          value.textContent = input.value + spec[4];
          apply();
          self.requestRender();
        });
        row.append(input, value);
        box.appendChild(row);
      });
      box.appendChild(el("p", "texture-dialog-note", "Changes preview live on the canvas and in the live preview."));
      dialog.blocksCanvas = true;
      dialog.onClose = function (applied) {
        if (applied) doc.endChange();
        else doc.cancelChange();
        self.requestRender();
      };
      dialog.commitOnSave = function () { self.closeDialog(true); };
    });
  };

  // ——— keyboard ———

  /** Returns true when the key was handled. The host routes document keydown here while the pane is open. */
  proto.handleKeydown = function (e) {
    if (!this.session || !this.isOpen() || isTextInput(e.target)) return false;
    var key = e.key;
    var lower = key.length === 1 ? key.toLowerCase() : key;
    var mod = e.ctrlKey || e.metaKey;
    if (this.dialog) {
      if (key !== "Escape") return false;
      this.closeDialog(false);
      return true;
    }
    if (key === "Alt") { this.altDown = true; this.requestRender(); return false; }
    if ((key === " " || key === "Enter") && isButton(e.target)) return false;
    if (key === " " && !mod) {
      if (!this.spaceDown) { this.spaceDown = true; this.stage.classList.add("can-pan"); }
      e.preventDefault();
      return true;
    }
    if (mod && !e.altKey) {
      if (lower === "z" && !e.shiftKey) { e.preventDefault(); this.undo(); return true; }
      if ((lower === "z" && e.shiftKey) || lower === "y") { e.preventDefault(); this.redo(); return true; }
      if (lower === "a") { e.preventDefault(); this.selectAll(); return true; }
      if (lower === "c" && this.selection) { e.preventDefault(); this.copySelection(false); return true; }
      if (lower === "x" && this.selection) { e.preventDefault(); this.copySelection(true); return true; }
      if (lower === "d" && this.selection) { e.preventDefault(); this.selection = null; this.requestRender(); return true; }
      if (lower === "0") { e.preventDefault(); this.fit(); return true; }
      return false;
    }
    if (e.altKey) return false;
    if (key === "Escape") {
      if (this.dialog) { this.closeDialog(false); return true; }
      if (this.interaction) { this.finishInteraction(false); return true; }
      if (this.selection) { this.selection = null; this.requestRender(); return true; }
      return false;
    }
    if ((key === "Delete" || key === "Backspace") && this.selection) {
      var sel = this.selection;
      var doc = this.session.doc;
      doc.beginChange("Clear selection");
      doc.clearRegion(sel.x, sel.y, sel.w, sel.h);
      doc.endChange();
      e.preventDefault();
      return true;
    }
    if (key.indexOf("Arrow") === 0 && this.selection && !this.interaction) {
      var step = e.shiftKey ? 8 : 1;
      this.moveSelectionBy(key === "ArrowLeft" ? -step : key === "ArrowRight" ? step : 0, key === "ArrowUp" ? -step : key === "ArrowDown" ? step : 0);
      e.preventDefault();
      return true;
    }
    if (e.repeat && (lower === "c")) { e.preventDefault(); return true; }
    var tool = TOOLS.filter(function (t) { return t.key === lower; })[0];
    if (tool && !e.shiftKey) { this.setTool(tool.id); e.preventDefault(); return true; }
    switch (lower) {
      case "g": this.showGrid = !this.showGrid; this.savePrefs(); this.syncToolUi(); this.requestRender(); return true;
      case "x": this.swapColors(); return true;
      case "z": this.undo(); return true;
      case "y": this.redo(); return true;
      case "[": this.setSize(this.size - 1); this.syncToolUi(); return true;
      case "]": this.setSize(this.size + 1); this.syncToolUi(); return true;
      case "+": case "=": this.zoomStep(1); return true;
      case "-": case "_": this.zoomStep(-1); return true;
      case "0": this.fit(); return true;
      case "c": this.setComparing(true); return true;
    }
    return false;
  };

  proto.handleKeyup = function (e) {
    if (e.key === "Alt") { this.altDown = false; this.requestRender(); }
    if (e.key === " ") { this.spaceDown = false; this.stage.classList.remove("can-pan"); }
    if (e.key === "c" || e.key === "C") this.setComparing(false);
  };

  /** Clears held-key state when the window loses focus mid-shortcut. */
  proto.resetKeys = function () {
    this.altDown = false;
    this.spaceDown = false;
    this.stage.classList.remove("can-pan");
    this.setComparing(false);
  };

  proto.selectAll = function () {
    var doc = this.session.doc;
    this.setTool("select");
    this.selection = { x: 0, y: 0, w: doc.width, h: doc.height };
    this.requestRender();
  };

  var api = {
    /** The page has one texture pane; `current` is its editor (handy from the devtools console). */
    current: null,
    create: function (element, host) {
      api.current = new TextureEditor(element, host);
      return api.current;
    },
    TOOLS: TOOLS
  };
  root.CastledTextureEditor = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
