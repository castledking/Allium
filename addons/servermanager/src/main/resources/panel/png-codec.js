(function (root, factory) {
  var api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  root.CastledPng = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict";

  /**
   * Minimal PNG codec for the texture editor.
   *
   * Drawing a PNG through <img>/canvas is not exact: browsers colour-manage files that
   * carry gAMA/iCCP chunks, and the canvas stores premultiplied alpha, so semi-transparent
   * pixels come back with shifted RGB. A texture editor has to hand back the very pixels
   * it was given, so decoding and encoding happen here on raw RGBA bytes instead.
   *
   * decode() accepts every standard colour type, bit depth and Adam7 interlacing.
   * encode() always writes 8-bit RGBA, which every PNG reader (and Minecraft) accepts.
   */

  var SIGNATURE = [137, 80, 78, 71, 13, 10, 26, 10];

  /** Refuse anything larger than 4096×4096 so a stray huge file cannot exhaust memory. */
  var MAX_PIXELS = 4096 * 4096;

  var CHANNELS = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 };
  var VALID_DEPTHS = { 0: [1, 2, 4, 8, 16], 2: [8, 16], 3: [1, 2, 4, 8], 4: [8, 16], 6: [8, 16] };

  // Adam7 passes: [xStart, yStart, xStep, yStep]
  var ADAM7 = [[0, 0, 8, 8], [4, 0, 8, 8], [0, 4, 4, 8], [2, 0, 4, 4], [0, 2, 2, 4], [1, 0, 2, 2], [0, 1, 1, 2]];

  var CRC_TABLE = (function () {
    var table = new Uint32Array(256);
    for (var n = 0; n < 256; n++) {
      var c = n;
      for (var k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
      table[n] = c >>> 0;
    }
    return table;
  })();

  function crc32(bytes, start, end) {
    var c = 0xffffffff;
    for (var i = start; i < end; i++) c = CRC_TABLE[(c ^ bytes[i]) & 0xff] ^ (c >>> 8);
    return (c ^ 0xffffffff) >>> 0;
  }

  function readUint32(bytes, offset) {
    return ((bytes[offset] << 24) | (bytes[offset + 1] << 16) | (bytes[offset + 2] << 8) | bytes[offset + 3]) >>> 0;
  }

  function writeUint32(bytes, offset, value) {
    bytes[offset] = (value >>> 24) & 0xff;
    bytes[offset + 1] = (value >>> 16) & 0xff;
    bytes[offset + 2] = (value >>> 8) & 0xff;
    bytes[offset + 3] = value & 0xff;
  }

  function chunkType(bytes, offset) {
    return String.fromCharCode(bytes[offset], bytes[offset + 1], bytes[offset + 2], bytes[offset + 3]);
  }

  /** zlib (RFC 1950) inflate/deflate through the platform's Compression Streams. */
  function transform(bytes, StreamType) {
    if (typeof StreamType !== "function") {
      return Promise.reject(new Error("This browser cannot read or write PNG data (Compression Streams are unavailable)."));
    }
    var stream = new Blob([bytes]).stream().pipeThrough(new StreamType("deflate"));
    return new Response(stream).arrayBuffer().then(function (buffer) { return new Uint8Array(buffer); });
  }

  function inflate(bytes) {
    return transform(bytes, typeof DecompressionStream === "undefined" ? undefined : DecompressionStream);
  }

  function deflate(bytes) {
    return transform(bytes, typeof CompressionStream === "undefined" ? undefined : CompressionStream);
  }

  function isPng(bytes) {
    if (!bytes || bytes.length < SIGNATURE.length) return false;
    for (var i = 0; i < SIGNATURE.length; i++) if (bytes[i] !== SIGNATURE[i]) return false;
    return true;
  }

  function parseChunks(bytes) {
    if (!isPng(bytes)) throw new Error("Not a PNG file.");
    var offset = SIGNATURE.length;
    var header = null;
    var palette = null;
    var transparency = null;
    var data = [];
    var dataLength = 0;
    while (offset + 8 <= bytes.length) {
      var length = readUint32(bytes, offset);
      var type = chunkType(bytes, offset + 4);
      var start = offset + 8;
      var end = start + length;
      if (end + 4 > bytes.length) throw new Error("PNG is truncated (" + type + " chunk).");
      if (type === "IHDR") {
        header = {
          width: readUint32(bytes, start),
          height: readUint32(bytes, start + 4),
          bitDepth: bytes[start + 8],
          colorType: bytes[start + 9],
          interlace: bytes[start + 12]
        };
      } else if (type === "PLTE") {
        palette = bytes.subarray(start, end);
      } else if (type === "tRNS") {
        transparency = bytes.subarray(start, end);
      } else if (type === "IDAT") {
        data.push(bytes.subarray(start, end));
        dataLength += length;
      } else if (type === "IEND") {
        break;
      }
      offset = end + 4;
    }
    if (!header) throw new Error("PNG has no header.");
    if (!data.length) throw new Error("PNG has no image data.");
    var joined = new Uint8Array(dataLength);
    var at = 0;
    data.forEach(function (part) { joined.set(part, at); at += part.length; });
    return { header: header, palette: palette, transparency: transparency, data: joined };
  }

  function validateHeader(header) {
    var depths = VALID_DEPTHS[header.colorType];
    if (!depths) throw new Error("Unsupported PNG colour type " + header.colorType + ".");
    if (depths.indexOf(header.bitDepth) < 0) {
      throw new Error("Unsupported PNG bit depth " + header.bitDepth + " for colour type " + header.colorType + ".");
    }
    if (header.interlace > 1) throw new Error("Unsupported PNG interlace method.");
    if (!header.width || !header.height) throw new Error("PNG has no pixels.");
    if (header.width * header.height > MAX_PIXELS) {
      throw new Error("Image is " + header.width + "×" + header.height + "; the texture editor supports up to 4096×4096.");
    }
  }

  function paeth(a, b, c) {
    var p = a + b - c;
    var pa = Math.abs(p - a);
    var pb = Math.abs(p - b);
    var pc = Math.abs(p - c);
    if (pa <= pb && pa <= pc) return a;
    return pb <= pc ? b : c;
  }

  /** Reverses the per-scanline filters of one (sub)image in place. */
  function unfilter(raw, offset, rowBytes, rows, bpp) {
    var previous = new Uint8Array(rowBytes);
    var out = new Uint8Array(rowBytes * rows);
    for (var y = 0; y < rows; y++) {
      if (offset >= raw.length) throw new Error("PNG image data is truncated.");
      var filter = raw[offset++];
      var row = out.subarray(y * rowBytes, (y + 1) * rowBytes);
      if (offset + rowBytes > raw.length) throw new Error("PNG image data is truncated.");
      row.set(raw.subarray(offset, offset + rowBytes));
      offset += rowBytes;
      var x;
      switch (filter) {
        case 0:
          break;
        case 1:
          for (x = bpp; x < rowBytes; x++) row[x] = (row[x] + row[x - bpp]) & 0xff;
          break;
        case 2:
          for (x = 0; x < rowBytes; x++) row[x] = (row[x] + previous[x]) & 0xff;
          break;
        case 3:
          for (x = 0; x < rowBytes; x++) {
            var left = x >= bpp ? row[x - bpp] : 0;
            row[x] = (row[x] + ((left + previous[x]) >> 1)) & 0xff;
          }
          break;
        case 4:
          for (x = 0; x < rowBytes; x++) {
            var a = x >= bpp ? row[x - bpp] : 0;
            var c = x >= bpp ? previous[x - bpp] : 0;
            row[x] = (row[x] + paeth(a, previous[x], c)) & 0xff;
          }
          break;
        default:
          throw new Error("PNG uses an unknown filter type " + filter + ".");
      }
      previous = row;
    }
    return { pixels: out, offset: offset };
  }

  /** Builds a function returning the n-th raw sample (bit depth units) of a scanline. */
  function sampleReader(bitDepth) {
    if (bitDepth === 8) return function (row, n) { return row[n]; };
    if (bitDepth === 16) return function (row, n) { return (row[n * 2] << 8) | row[n * 2 + 1]; };
    var perByte = 8 / bitDepth;
    var mask = (1 << bitDepth) - 1;
    return function (row, n) {
      var byte = row[Math.floor(n / perByte)];
      var shift = 8 - bitDepth * (n % perByte + 1);
      return (byte >> shift) & mask;
    };
  }

  function decodeImage(parsed, raw) {
    var header = parsed.header;
    var width = header.width;
    var height = header.height;
    var depth = header.bitDepth;
    var type = header.colorType;
    var channels = CHANNELS[type];
    var bitsPerPixel = channels * depth;
    var bpp = Math.max(1, bitsPerPixel >> 3);
    var out = new Uint8ClampedArray(width * height * 4);
    var read = sampleReader(depth);
    var maxSample = (1 << depth) - 1;
    var scale = depth === 16 ? null : 255 / maxSample;
    var to8 = depth === 16
      ? function (v) { return v >> 8; }
      : function (v) { return Math.round(v * scale); };

    var palette = parsed.palette;
    var trns = parsed.transparency;
    var transparentGray = type === 0 && trns && trns.length >= 2 ? (trns[0] << 8) | trns[1] : -1;
    var transparentRgb = type === 2 && trns && trns.length >= 6
      ? [(trns[0] << 8) | trns[1], (trns[2] << 8) | trns[3], (trns[4] << 8) | trns[5]]
      : null;
    if (type === 3 && !palette) throw new Error("Palette PNG has no palette.");

    var passes = header.interlace === 1 ? ADAM7 : [[0, 0, 1, 1]];
    var offset = 0;
    passes.forEach(function (pass) {
      var passWidth = width > pass[0] ? Math.ceil((width - pass[0]) / pass[2]) : 0;
      var passHeight = height > pass[1] ? Math.ceil((height - pass[1]) / pass[3]) : 0;
      if (!passWidth || !passHeight) return;
      var rowBytes = Math.ceil(passWidth * bitsPerPixel / 8);
      var result = unfilter(raw, offset, rowBytes, passHeight, bpp);
      offset = result.offset;
      for (var j = 0; j < passHeight; j++) {
        var row = result.pixels.subarray(j * rowBytes, (j + 1) * rowBytes);
        var y = pass[1] + j * pass[3];
        for (var i = 0; i < passWidth; i++) {
          var x = pass[0] + i * pass[2];
          var o = (y * width + x) * 4;
          var s = i * channels;
          var r, g, b, alpha;
          if (type === 0) {
            var gray = read(row, s);
            r = g = b = to8(gray);
            alpha = gray === transparentGray ? 0 : 255;
          } else if (type === 2) {
            var rr = read(row, s), gg = read(row, s + 1), bb = read(row, s + 2);
            r = to8(rr); g = to8(gg); b = to8(bb);
            alpha = transparentRgb && rr === transparentRgb[0] && gg === transparentRgb[1] && bb === transparentRgb[2] ? 0 : 255;
          } else if (type === 3) {
            var index = read(row, s);
            if (index * 3 + 2 < palette.length) {
              r = palette[index * 3]; g = palette[index * 3 + 1]; b = palette[index * 3 + 2];
            } else {
              r = g = b = 0;
            }
            alpha = trns && index < trns.length ? trns[index] : 255;
          } else if (type === 4) {
            r = g = b = to8(read(row, s));
            alpha = to8(read(row, s + 1));
          } else {
            r = to8(read(row, s)); g = to8(read(row, s + 1)); b = to8(read(row, s + 2));
            alpha = to8(read(row, s + 3));
          }
          out[o] = r; out[o + 1] = g; out[o + 2] = b; out[o + 3] = alpha;
        }
      }
    });
    return out;
  }

  /** Decodes PNG bytes into { width, height, data: Uint8ClampedArray (RGBA) }. */
  function decode(bytes) {
    var input = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    var parsed;
    try {
      parsed = parseChunks(input);
      validateHeader(parsed.header);
    } catch (err) {
      return Promise.reject(err);
    }
    return inflate(parsed.data).then(function (raw) {
      return {
        width: parsed.header.width,
        height: parsed.header.height,
        data: decodeImage(parsed, raw),
        bitDepth: parsed.header.bitDepth,
        colorType: parsed.header.colorType
      };
    });
  }

  /**
   * Applies the per-row filter giving the smallest sum of absolute residuals, the
   * heuristic the PNG specification recommends for truecolour images.
   */
  function filterRows(rgba, width, height) {
    var rowBytes = width * 4;
    var out = new Uint8Array((rowBytes + 1) * height);
    var candidate = new Uint8Array(rowBytes);
    var best = new Uint8Array(rowBytes);
    var empty = new Uint8Array(rowBytes);
    for (var y = 0; y < height; y++) {
      var row = rgba.subarray(y * rowBytes, (y + 1) * rowBytes);
      var up = y > 0 ? rgba.subarray((y - 1) * rowBytes, y * rowBytes) : empty;
      var bestFilter = 0;
      var bestScore = Infinity;
      for (var filter = 0; filter < 5; filter++) {
        var score = 0;
        for (var x = 0; x < rowBytes; x++) {
          var left = x >= 4 ? row[x - 4] : 0;
          var upLeft = x >= 4 ? up[x - 4] : 0;
          var predictor = filter === 0 ? 0
            : filter === 1 ? left
            : filter === 2 ? up[x]
            : filter === 3 ? (left + up[x]) >> 1
            : paeth(left, up[x], upLeft);
          var value = (row[x] - predictor) & 0xff;
          candidate[x] = value;
          score += value < 128 ? value : 256 - value;
          if (score >= bestScore) break;
        }
        if (score < bestScore) {
          bestScore = score;
          bestFilter = filter;
          var swap = best; best = candidate; candidate = swap;
        }
      }
      var at = y * (rowBytes + 1);
      out[at] = bestFilter;
      out.set(best, at + 1);
    }
    return out;
  }

  function chunk(type, data) {
    var bytes = new Uint8Array(12 + data.length);
    writeUint32(bytes, 0, data.length);
    for (var i = 0; i < 4; i++) bytes[4 + i] = type.charCodeAt(i);
    bytes.set(data, 8);
    writeUint32(bytes, 8 + data.length, crc32(bytes, 4, 8 + data.length));
    return bytes;
  }

  /** Encodes RGBA pixels as an 8-bit RGBA PNG. Resolves to a Uint8Array. */
  function encode(width, height, rgba) {
    if (!width || !height || rgba.length !== width * height * 4) {
      return Promise.reject(new Error("Pixel data does not match the image size."));
    }
    var pixels = rgba instanceof Uint8Array ? rgba : new Uint8Array(rgba.buffer, rgba.byteOffset, rgba.byteLength);
    return deflate(filterRows(pixels, width, height)).then(function (compressed) {
      var header = new Uint8Array(13);
      writeUint32(header, 0, width);
      writeUint32(header, 4, height);
      header[8] = 8;  // bit depth
      header[9] = 6;  // RGBA
      var parts = [new Uint8Array(SIGNATURE), chunk("IHDR", header), chunk("IDAT", compressed), chunk("IEND", new Uint8Array(0))];
      var total = parts.reduce(function (sum, part) { return sum + part.length; }, 0);
      var out = new Uint8Array(total);
      var at = 0;
      parts.forEach(function (part) { out.set(part, at); at += part.length; });
      return out;
    });
  }

  /** Reads the dimensions from a PNG header without decoding it, or null. */
  function readSize(bytes) {
    if (!isPng(bytes) || bytes.length < 24 || chunkType(bytes, 12) !== "IHDR") return null;
    return { width: readUint32(bytes, 16), height: readUint32(bytes, 20) };
  }

  return {
    decode: decode,
    encode: encode,
    isPng: isPng,
    readSize: readSize,
    crc32: crc32,
    MAX_PIXELS: MAX_PIXELS
  };
});
