const assert = require("node:assert/strict");
const test = require("node:test");
const zlib = require("node:zlib");
const png = require("../../main/resources/panel/png-codec.js");
const fixtures = require("./png-codec.fixtures.json");

// Fixtures were written by Pillow and ImageMagick, and their expected pixels are what
// Pillow decodes them to; 16-bit samples are expected as their high byte.
for (const [name, fixture] of Object.entries(fixtures)) {
  test(`decodes ${name} exactly`, async () => {
    const image = await png.decode(Buffer.from(fixture.png, "base64"));
    assert.equal(image.width, fixture.width);
    assert.equal(image.height, fixture.height);
    assert.equal(Buffer.from(image.data).toString("hex"), fixture.rgba);
  });
}

test("semi-transparent pixels survive an encode/decode round trip unchanged", async () => {
  const width = 7;
  const height = 5;
  const rgba = new Uint8ClampedArray(width * height * 4);
  for (let i = 0; i < rgba.length; i++) rgba[i] = (i * 73 + 11) % 256;
  rgba[3] = 1;  // nearly transparent: a canvas would lose this pixel's colour
  const encoded = await png.encode(width, height, rgba);
  assert.ok(png.isPng(encoded));
  const decoded = await png.decode(encoded);
  assert.deepEqual(Array.from(decoded.data), Array.from(rgba));
});

test("encoded files are valid zlib PNGs that other decoders accept", async () => {
  const rgba = new Uint8ClampedArray(16 * 16 * 4).fill(200);
  const encoded = await png.encode(16, 16, rgba);
  // IHDR: 16x16, 8-bit, colour type 6
  assert.deepEqual(png.readSize(encoded), { width: 16, height: 16 });
  assert.equal(encoded[24], 8);
  assert.equal(encoded[25], 6);
  // The IDAT payload must inflate with a standard zlib implementation.
  const idatLength = encoded.readUInt32BE ? encoded.readUInt32BE(33) : new DataView(encoded.buffer).getUint32(33);
  const idat = Buffer.from(encoded.subarray(41, 41 + idatLength));
  const raw = zlib.inflateSync(idat);
  assert.equal(raw.length, (16 * 4 + 1) * 16);
});

test("chunk checksums match the PNG specification", async () => {
  const encoded = await png.encode(1, 1, new Uint8ClampedArray([1, 2, 3, 4]));
  // IHDR chunk: length(4) type(4) data(13) crc(4) starting at offset 8
  const crc = png.crc32(encoded, 12, 12 + 4 + 13);
  const stored = ((encoded[29] << 24) | (encoded[30] << 16) | (encoded[31] << 8) | encoded[32]) >>> 0;
  assert.equal(crc, stored);
});

test("non-PNG input is rejected with a readable error", async () => {
  await assert.rejects(png.decode(Buffer.from("not a png")), /Not a PNG/);
});

test("images above the size limit are refused before inflating", async () => {
  const fixture = Buffer.from(fixtures.rgba8.png, "base64");
  const huge = Buffer.from(fixture);
  huge.writeUInt32BE(5000, 16);
  huge.writeUInt32BE(5000, 20);
  await assert.rejects(png.decode(huge), /4096/);
});

test("truncated image data is reported rather than decoded as garbage", async () => {
  const width = 4;
  const height = 4;
  const raw = Buffer.alloc((width * 4 + 1) * 2);  // only two of four rows
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8;
  ihdr[9] = 6;
  const chunk = (type, data) => {
    const out = Buffer.alloc(12 + data.length);
    out.writeUInt32BE(data.length, 0);
    out.write(type, 4, "latin1");
    data.copy(out, 8);
    out.writeUInt32BE(png.crc32(out, 4, 8 + data.length), 8 + data.length);
    return out;
  };
  const file = Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk("IHDR", ihdr),
    chunk("IDAT", zlib.deflateSync(raw)),
    chunk("IEND", Buffer.alloc(0)),
  ]);
  await assert.rejects(png.decode(file), /truncated/);
});
