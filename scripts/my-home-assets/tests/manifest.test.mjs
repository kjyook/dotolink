import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CACHE_CONTROL, createManifest, expectedAssets, objectKey, readManifest,
  sha256, strictJson, validateManifest, verifyImage, webpDimensions } from '../manifest.mjs';

function image(width, height) {
  // Synthetic VP8L header fixture, not evidence of platform image decoding.
  const bytes = Buffer.alloc(26);
  bytes.write('RIFF'); bytes.writeUInt32LE(18, 4); bytes.write('WEBPVP8L', 8);
  bytes.writeUInt32LE(5, 16); bytes[20] = 0x2f;
  bytes.writeUInt32LE(((height - 1) << 14) | (width - 1), 21);
  return bytes;
}
const records = () => expectedAssets().map(metadata => {
  const bytes = image(metadata.width, metadata.height), record = { ...metadata,
    bytes: bytes.length, mime: 'image/webp', sha256: sha256(bytes) };
  return { ...record, key: objectKey(record) };
});

test('201 images cover exactly 84 pairs, 23 thumbnails and ten current theme views', () => {
  const result = createManifest(records().reverse());
  assert.equal(result.manifest.assets.length, 201);
  assert.equal(result.manifest.assets.filter(record => record.id.startsWith('avatar.')).length, 168);
  assert.equal(result.manifest.assets.filter(record => record.id.endsWith('.thumbnail')).length, 23);
  assert.ok(result.manifest.assets.every(record => !record.id.includes('furniture')));
  assert.deepEqual(readManifest(result.bytes, { manifestSha256: result.sha256 }), result);
  assert.equal(CACHE_CONTROL, 'public,max-age=31536000,immutable');
});

test('strict JSON rejects duplicate decoded keys, invalid UTF-8 and excessive nesting', () => {
  assert.throws(() => strictJson(Buffer.from('{"id":1,"\\u0069d":2}')), /DUPLICATE_KEY/);
  assert.throws(() => strictJson(Buffer.from([0xff])), /MANIFEST_JSON/);
  assert.throws(() => strictJson(Buffer.from('['.repeat(13) + '0' + ']'.repeat(13))), /MANIFEST_DEPTH/);
  assert.throws(() => strictJson(Buffer.alloc(256 * 1024 + 1)), /MANIFEST_SIZE/);
  assert.deepEqual(strictJson(Buffer.from('{"a":"braces {[]}: and escaped \\" text","b":{"a":1}}')), { a: 'braces {[]}: and escaped " text', b: { a: 1 } });
});

test('rejects furniture, missing or repeated density, unknown members and wrong geometry', () => {
  const base = createManifest(records()).manifest;
  for (const edit of [
    value => { value.assets[0].id = 'furniture.bed'; },
    value => { value.assets.pop(); },
    value => { value.assets[1] = value.assets[0]; },
    value => { value.assets[0].scale = 3; },
    value => { value.assets[0].width = 0; },
    value => { value.assets[0].url = 'https://unexpected.invalid/image.webp'; },
    value => { value.geometryVersion = 'unknown'; },
    value => { value.catalogVersion = 'my-home-v1'; },
  ]) { const value = structuredClone(base); edit(value); assert.throws(() => validateManifest(value)); }
});

test('rejects noncanonical serialization, wrong pins and untrusted object paths', () => {
  const result = createManifest(records());
  assert.throws(() => readManifest(Buffer.concat([result.bytes, Buffer.from('\n')])), /MANIFEST_CANONICAL/);
  assert.throws(() => readManifest(result.bytes, { manifestSha256: '0'.repeat(64) }), /MANIFEST_PIN/);
  assert.throws(() => readManifest(result.bytes, { releaseId: 'my-home-v2-r2' }), /MANIFEST_PIN/);
  for (const key of ['../secret', '/absolute.webp', 'objects/x.webp?token=x', 'https://other.invalid/a']) {
    const value = structuredClone(result.manifest); value.assets[0].key = key;
    assert.throws(() => validateManifest(value), /MANIFEST_ASSET/);
  }
});

test('bounds individual and aggregate payload and checks bytes/hash/encoded dimensions', () => {
  const result = createManifest(records());
  let value = structuredClone(result.manifest); value.assets[0].bytes = 8 * 1024 * 1024 + 1;
  assert.throws(() => validateManifest(value), /IMAGE_SIZE/);
  value = structuredClone(result.manifest); value.assets.forEach(record => { record.bytes = 8 * 1024 * 1024; });
  assert.throws(() => validateManifest(value), /RELEASE_SIZE/);
  const record = result.manifest.assets[0], bytes = image(record.width, record.height);
  assert.deepEqual(webpDimensions(bytes), [record.width, record.height]); verifyImage(bytes, record);
  assert.throws(() => verifyImage(bytes.subarray(1), record), /IMAGE_SIZE/);
  assert.throws(() => verifyImage(Buffer.alloc(bytes.length), record), /IMAGE_HASH/);
  const wrong = image(1, 1);
  assert.throws(() => verifyImage(wrong, { ...record, sha256: sha256(wrong) }), /IMAGE_DIMENSIONS/);
});

test('rejects animation, an empty extended canvas, inconsistent frames and trailing bytes', () => {
  const extended = Buffer.alloc(30);
  extended.write('RIFF'); extended.writeUInt32LE(22, 4); extended.write('WEBPVP8X', 8);
  extended.writeUInt32LE(10, 16); extended.writeUIntLE(511, 24, 3); extended.writeUIntLE(511, 27, 3);
  assert.throws(() => webpDimensions(extended), /IMAGE_FORMAT/);
  const withFrame = Buffer.concat([extended, image(512, 512).subarray(12)]);
  withFrame.writeUInt32LE(withFrame.length - 8, 4);
  assert.deepEqual(webpDimensions(withFrame), [512, 512]);
  const animated = Buffer.from(withFrame); animated[20] = 2;
  assert.throws(() => webpDimensions(animated), /IMAGE_FORMAT/);
  const inconsistent = Buffer.from(withFrame); inconsistent.writeUIntLE(510, 24, 3);
  assert.throws(() => webpDimensions(inconsistent), /IMAGE_DIMENSIONS/);
  const trailing = Buffer.concat([image(512, 512), Buffer.from([0])]); trailing.writeUInt32LE(trailing.length - 8, 4);
  assert.throws(() => webpDimensions(trailing), /IMAGE_FORMAT/);
  const duplicate = Buffer.concat([image(512, 512), image(512, 512).subarray(12)]); duplicate.writeUInt32LE(duplicate.length - 8, 4);
  assert.throws(() => webpDimensions(duplicate), /IMAGE_FORMAT/);
});
