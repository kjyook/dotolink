import { createRequire } from 'node:module';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { dirname, resolve, join } from 'node:path';
import { readFileSync, writeFileSync, mkdirSync, realpathSync } from 'node:fs';
import { createHash } from 'node:crypto';
import assert from 'node:assert/strict';
const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../../../..');
const output = resolve(process.argv[2] ?? join(root, 'frontend/apps/native/assets/my-home/review'));
const require = createRequire(realpathSync(join(root, 'node_modules/vitest/package.json')));
const { createServer } = await import(pathToFileURL(require.resolve('vite')).href);
const server = await createServer({
  root,
  configFile: false,
  ssr: { noExternal: ['@pinpop/shared'] },
  server: { middlewareMode: true },
  appType: 'custom',
});
try {
  const shared = await server.ssrLoadModule(
    '/frontend/packages/shared/src/my-home-customization/index.ts',
  );
  const { enumerateExpectedAvatars } = await server.ssrLoadModule(
    '/frontend/packages/shared/src/my-home-customization/fixtures/enumerate.ts',
  );
  const { resolveMyHomeScene } = await server.ssrLoadModule(
    '/frontend/apps/native/src/features/my-home/assets/recipe.ts',
  );
  const fixture = JSON.parse(
    readFileSync(
      join(root, 'frontend/packages/shared/src/my-home-customization/fixtures/launch-v1.json'),
      'utf8',
    ),
  );
  const assetRoot = join(root, 'frontend/apps/native/assets/my-home');
  const manifest = JSON.parse(readFileSync(join(assetRoot, 'manifest.json')));
  const provenance = JSON.parse(readFileSync(join(assetRoot, 'provenance.json')));
  const hashes = new Map(provenance.files.map((f) => [f.path, f.sha256]));
  const key = (s) => [s.bodyId, s.outfitId ?? '-'].join('|');
  const cases = [];
  const seen = new Set();
  const layers = (xs) =>
    xs.map((l) => ({
      id: l.id,
      file: l.asset.file,
      sha256: hashes.get(l.asset.file),
      x: l.x,
      y: l.y,
      order: l.asset.order,
    }));
  for (const avatar of enumerateExpectedAvatars(fixture)) {
    const selection = shared.readMyHomeSelection({
      ...shared.createDefaultMyHomeSelection(),
      ...avatar,
    });
    const recipe = resolveMyHomeScene(selection);
    const caseKey = key(selection);
    assert(!seen.has(caseKey));
    seen.add(caseKey);
    const id = String(cases.length + 1).padStart(4, '0');
    cases.push({
      id,
      key: caseKey,
      selection,
      layers: layers(recipe.avatar),
      assetId: recipe.avatar[0].id,
      image: `../${recipe.avatar[0].asset.file}`,
      image2x: `../${recipe.avatar[0].asset.files.find((f) => f.scale === 2).file}`,
      densities: recipe.avatar[0].asset.files,
    });
  }
  assert.equal(cases.length, fixture.expectedAvatarCount);
  for (const outfitId of fixture.retiredItemIds)
    assert.throws(
      () => resolveMyHomeScene({ ...shared.createDefaultMyHomeSelection(), outfitId }),
      shared.MyHomeContractViolation,
    );
  const rooms = [];
  for (const theme of shared.MY_HOME_CATALOG.filter((i) => i.category === 'THEME'))
    for (const resting of ['furniture.bed', 'furniture.hideaway']) {
      const selection = shared.readMyHomeSelection({
        ...shared.createDefaultMyHomeSelection(),
        home: {
          themeId: theme.id,
          slots: {
            resting,
            lighting: 'furniture.lamp',
            greenery: 'furniture.plant',
            shelf: 'furniture.bookshelf',
            floor: 'furniture.rug',
          },
        },
      });
      const recipe = resolveMyHomeScene(selection);
      rooms.push({
        selection,
        room: layers(recipe.room),
        avatar: layers(recipe.avatar),
        avatarRect: recipe.avatarRect,
      });
    }
  mkdirSync(output, { recursive: true });
  writeFileSync(join(output, 'cases.json'), JSON.stringify(cases));
  writeFileSync(join(output, 'room-cases.json'), JSON.stringify(rooms));
  writeFileSync(
    join(output, 'coverage.json'),
    JSON.stringify(
      {
        catalogVersion: manifest.catalogVersion,
        total: cases.length,
        allowed: cases.length,
        retiredItemsRejected: fixture.retiredItemIds.length,
        fixtureSha256: createHash('sha256').update(JSON.stringify(fixture)).digest('hex'),
        artworkStatus: manifest.artworkStatus,
      },
      null,
      2,
    ),
  );
  console.log(JSON.stringify({ output, allowed: cases.length, rooms: rooms.length }));
} finally {
  await server.close();
}
