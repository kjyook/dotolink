import { createHash } from 'node:crypto';

export const SCHEMA = 'pinpop-my-home-assets.v1';
export const CATALOG = 'my-home-v3';
export const GEOMETRY = 'squirrel-motion-v2';
export const DEFAULT_RELEASE = 'my-home-v3-r1';
export const MAX_MANIFEST_BYTES = 256 * 1024;
export const MAX_IMAGE_BYTES = 8 * 1024 * 1024;
export const MAX_RELEASE_BYTES = 40 * 1024 * 1024;
export const CACHE_CONTROL = 'public,max-age=31536000,immutable';
export const BODIES = Object.freeze(['acorn', 'chestnut', 'milk-cream', 'black-sesame',
  'cookie-patches', 'honey-butter', 'strawberry-milk', 'mint-choco', 'blueberry',
  'matcha-forest', 'autumn-maple', 'starry-night']);
export const OUTFITS = Object.freeze(['moonlight-pajamas', 'honey-bear', 'cloud-bunny',
  'clover-frog', 'forest-mushroom', 'butter-chick']);
const V2_THEMES = Object.freeze(['cozy', 'sunny-forest', 'starry-forest']);
export const THEMES = Object.freeze([...V2_THEMES, 'cozy-attic', 'rainy-bookroom']);
export function themesForCatalog(catalog) {
  if (catalog === 'my-home-v2') return V2_THEMES;
  if (catalog === CATALOG) return THEMES;
  return fail('MANIFEST_VERSION');
}
export const ITEMS = Object.freeze([...BODIES.map(id => `body.${id}`),
  ...OUTFITS.map(id => `outfit.${id}`), ...THEMES.map(id => `theme.${id}`)]);
export class AssetError extends Error {
  constructor(code) { super(code); this.name = 'AssetError'; this.code = code; }
}
export const fail = code => { throw new AssetError(code); };
export const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
export const validSha = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value);
export const validRelease = value => typeof value === 'string' && /^my-home-v[23]-r[1-9][0-9]{0,8}$/.test(value);
export function catalogForRelease(releaseId) {
  if (!validRelease(releaseId)) fail('RELEASE_ID');
  return releaseId.startsWith('my-home-v2-') ? 'my-home-v2' : CATALOG;
}
export const compareAssets = (a, b) => a.id < b.id ? -1 : a.id > b.id ? 1 : a.scale - b.scale;
export const assetName = ({ id, scale }) => `${id}${scale === 2 ? '@2x' : ''}.webp`;
export const objectKey = record => `objects/${record.sha256}/${assetName(record)}`;
export function exact(value, keys, code = 'MANIFEST_SHAPE') {
  if (!value || typeof value !== 'object' || Array.isArray(value)
    || Object.keys(value).sort().join('\0') !== [...keys].sort().join('\0')) fail(code);
}

export function expectedAssets(catalog = CATALOG) {
  const themes = themesForCatalog(catalog);
  const items = [...BODIES.map(id => `body.${id}`), ...OUTFITS.map(id => `outfit.${id}`), ...themes.map(id => `theme.${id}`)];
  const result = [];
  for (const body of BODIES) for (const outfit of ['none', ...OUTFITS]) for (const scale of [1, 2])
    result.push({ id: `avatar.${body}.${outfit}`, scale, width: 512 * scale, height: 512 * scale });
  for (const item of items) result.push({ id: `${item}.thumbnail`, scale: 1, width: 128, height: 128 });
  for (const theme of themes) for (const view of ['hero', 'preview']) result.push({
    id: `theme.${theme}.${view}`, scale: 1,
    width: view === 'hero' ? 863 : 1448, height: view === 'hero' ? 1823 : 1086,
  });
  return result.sort(compareAssets);
}

export function canonicalBytes(value) {
  const sort = input => Array.isArray(input) ? input.map(sort)
    : input && typeof input === 'object'
      ? Object.fromEntries(Object.keys(input).sort().map(key => [key, sort(input[key])])) : input;
  return Buffer.from(`${JSON.stringify(sort(value))}\n`);
}

/** JSON.parse validates grammar; this second pass rejects decoded duplicate keys. */
export function strictJson(bytes, limit = MAX_MANIFEST_BYTES) {
  if (!(bytes instanceof Uint8Array) || bytes.byteLength > limit || bytes.byteLength === 0) fail('MANIFEST_SIZE');
  let text, value;
  try { text = new TextDecoder('utf-8', { fatal: true }).decode(bytes); value = JSON.parse(text); }
  catch { fail('MANIFEST_JSON'); }
  const stack = [];
  for (let index = 0; index < text.length; index++) {
    const character = text[index];
    if (character === '{' || character === '[') {
      stack.push(character === '{' ? new Set() : null);
      if (stack.length > 12) fail('MANIFEST_DEPTH');
    } else if (character === '}' || character === ']') stack.pop();
    else if (character === '"') {
      const start = index++;
      while (index < text.length && text[index] !== '"') {
        if (text[index] === '\\') index++;
        index++;
      }
      let after = index + 1;
      while (/\s/.test(text[after] ?? '') && after < text.length) after++;
      if (text[after] === ':') {
        const key = JSON.parse(text.slice(start, index + 1));
        const keys = stack.at(-1);
        if (!keys || keys.has(key)) fail('MANIFEST_DUPLICATE_KEY');
        keys.add(key);
      }
    }
  }
  return value;
}

export function validateManifest(manifest) {
  exact(manifest, ['schemaVersion', 'releaseId', 'catalogVersion', 'geometryVersion', 'assets']);
  if (manifest.schemaVersion !== SCHEMA || manifest.catalogVersion !== catalogForRelease(manifest.releaseId)
    || manifest.geometryVersion !== GEOMETRY || !validRelease(manifest.releaseId)) fail('MANIFEST_VERSION');
  const expected = new Map(expectedAssets(manifest.catalogVersion).map(value => [`${value.id}@${value.scale}`, value]));
  if (!Array.isArray(manifest.assets) || manifest.assets.length !== expected.size) fail('MANIFEST_INVENTORY');
  const seen = new Set();
  let total = 0;
  for (const record of manifest.assets) {
    exact(record, ['id', 'scale', 'key', 'bytes', 'width', 'height', 'mime', 'sha256']);
    const identity = `${record.id}@${record.scale}`, metadata = expected.get(identity);
    if (!metadata || seen.has(identity)) fail('MANIFEST_INVENTORY');
    seen.add(identity);
    if (record.scale !== metadata.scale || record.width !== metadata.width || record.height !== metadata.height)
      fail('MANIFEST_DIMENSIONS');
    if (!Number.isSafeInteger(record.bytes) || record.bytes <= 0 || record.bytes > MAX_IMAGE_BYTES) fail('IMAGE_SIZE');
    if (record.mime !== 'image/webp' || !validSha(record.sha256) || record.key !== objectKey(record)) fail('MANIFEST_ASSET');
    total += record.bytes;
  }
  if (seen.size !== expected.size || total > MAX_RELEASE_BYTES) fail('RELEASE_SIZE');
  return manifest;
}

export function createManifest(assets, releaseId = DEFAULT_RELEASE) {
  const manifest = validateManifest({ schemaVersion: SCHEMA, releaseId, catalogVersion: catalogForRelease(releaseId),
    geometryVersion: GEOMETRY, assets: [...assets].sort(compareAssets) });
  const bytes = canonicalBytes(manifest);
  if (bytes.length > MAX_MANIFEST_BYTES) fail('MANIFEST_SIZE');
  return { manifest, bytes, sha256: sha256(bytes) };
}

export function readManifest(bytes, { releaseId, manifestSha256 } = {}) {
  const manifest = validateManifest(strictJson(bytes));
  const result = createManifest(manifest.assets, manifest.releaseId);
  if (!result.bytes.equals(Buffer.from(bytes))) fail('MANIFEST_CANONICAL');
  if ((releaseId !== undefined && manifest.releaseId !== releaseId)
    || (manifestSha256 !== undefined && (!validSha(manifestSha256) || result.sha256 !== manifestSha256)))
    fail('MANIFEST_PIN');
  return result;
}

/** Read the encoded canvas without invoking a platform decoder. Native also checks decoded dimensions. */
export function webpDimensions(bytes) {
  if (bytes.length < 20 || bytes.toString('ascii', 0, 4) !== 'RIFF'
    || bytes.toString('ascii', 8, 12) !== 'WEBP' || bytes.readUInt32LE(4) !== bytes.length - 8) fail('IMAGE_FORMAT');
  let canvas, frame, offset = 12;
  for (; offset + 8 <= bytes.length;) {
    const type = bytes.toString('ascii', offset, offset + 4), length = bytes.readUInt32LE(offset + 4), data = offset + 8;
    if (data + length + (length % 2) > bytes.length) fail('IMAGE_FORMAT');
    if (type === 'ANIM' || type === 'ANMF') fail('IMAGE_FORMAT');
    if (type === 'VP8X') {
      if (offset !== 12 || length !== 10 || (bytes[data] & 0x02)) fail('IMAGE_FORMAT');
      canvas = [bytes.readUIntLE(data + 4, 3) + 1, bytes.readUIntLE(data + 7, 3) + 1];
    } else if (type === 'VP8L') {
      if (frame || length < 5 || bytes[data] !== 0x2f || (bytes.readUInt32LE(data + 1) >>> 29)) fail('IMAGE_FORMAT');
      const bits = bytes.readUInt32LE(data + 1);
      frame = [(bits & 0x3fff) + 1, ((bits >>> 14) & 0x3fff) + 1];
    } else if (type === 'VP8 ') {
      if (frame || length < 10 || (bytes[data] & 1)
        || !bytes.subarray(data + 3, data + 6).equals(Buffer.from([0x9d, 1, 0x2a]))) fail('IMAGE_FORMAT');
      frame = [bytes.readUInt16LE(data + 6) & 0x3fff, bytes.readUInt16LE(data + 8) & 0x3fff];
    }
    offset = data + length + (length % 2);
  }
  if (offset !== bytes.length || !frame) fail('IMAGE_FORMAT');
  if (canvas && canvas.some((value, index) => value !== frame[index])) fail('IMAGE_DIMENSIONS');
  canvas ??= frame;
  if (!canvas || canvas.some(value => value < 1 || value > 2048)) fail('IMAGE_DIMENSIONS');
  return canvas;
}

export function verifyImage(bytes, record) {
  if (bytes.length !== record.bytes || bytes.length > MAX_IMAGE_BYTES) fail('IMAGE_SIZE');
  if (sha256(bytes) !== record.sha256) fail('IMAGE_HASH');
  const [width, height] = webpDimensions(bytes);
  if (width !== record.width || height !== record.height) fail('IMAGE_DIMENSIONS');
}
