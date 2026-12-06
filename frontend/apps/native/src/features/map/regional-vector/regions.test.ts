import { expect, it } from 'vitest';
import { ART_REGIONS, artRegion, selectArtRegion, availableArtRegions, artRegionCandidates } from './regions';
import { validateRelease, validateTileJSON, ART_ORIGIN } from './raster-pack';
import { artPreviewBuild, artPreviewRuntime, readArtPreview } from './art-preview';
const revision = 'b'.repeat(64);
it('registers Seoul and the two deferred cities as lookup candidates', () => {
  expect(ART_REGIONS.map((r) => r.id)).toEqual(['seongsu','busan-seomyeon-jeonpo','daegu-central','seoul-city','daegu-city','busan-city']);
  expect(ART_REGIONS.filter((r) => r.municipal).every((r) => r.available && r.maxzoom === 19 && /^[a-f0-9]{64}$/.test(r.maskSha256!))).toBe(true);
  expect(availableArtRegions().map((r) => r.id)).toEqual(ART_REGIONS.map((r) => r.id));
  expect(artRegion('busan-seomyeon-jeonpo').bounds).toEqual([129.046,35.146,129.075,35.168]);
  expect(artRegion('daegu-central').bounds).toEqual([128.585,35.855,128.617,35.879]);
  expect(() => artRegion('__proto__')).toThrow();
});
it('chooses one greatest Mercator overlap, tie by ID, and rejects invalid viewports', () => {
  const busan = artRegion('busan-seomyeon-jeonpo'), daegu = artRegion('daegu-central');
  const neighborhoods = ART_REGIONS.filter((r) => !r.municipal);
  expect(selectArtRegion(busan.bounds, neighborhoods)?.id).toBe(busan.id);
  expect(selectArtRegion([128,35,130,36], neighborhoods)?.id).toBe(daegu.id);
  const equal = [{ ...daegu, bounds:busan.bounds }, busan];
  expect(selectArtRegion(busan.bounds, equal)?.id).toBe(busan.id);
  for (const bounds of [[0,0,1,1], [1,1,0,0], [0,-90,180,90], [NaN,0,1,1]])
    expect(selectArtRegion(bounds, [...ART_REGIONS])).toBeNull();
});
it.each([
  ['daegu-city', 'daegu-central', [128.4, 35.7, 128.41, 35.71]],
  ['busan-city', 'busan-seomyeon-jeonpo', [129.1, 35.2, 129.11, 35.21]],
] as const)('bounds %s fallback to its overlapping neighborhood only', (city, neighborhood, outside) => {
  expect(artRegionCandidates(artRegion(neighborhood).bounds).map((r) => r.id)).toEqual([city, neighborhood]);
  expect(artRegionCandidates(outside).map((r) => r.id)).toEqual([city]);
  expect(artRegionCandidates(artRegion(neighborhood).bounds,
    ART_REGIONS.map((r) => r.id === neighborhood ? { ...r, available: false } : r))
    .map((r) => r.id)).toEqual([city]);
  expect(artRegionCandidates(artRegion('seongsu').bounds).map((r) => r.id)).toEqual(['seoul-city']);
  expect(artRegionCandidates([0, 0, 1, 1])).toEqual([]);
});
it.each(ART_REGIONS)('binds release and TileJSON to $id, role and zoom without caller URLs', (region) => {
  const release = { schemaVersion:1, region:region.id, bounds:region.bounds, revision,
    base:{path:`/maps/${region.id}/${revision}/base/tilejson.json`,sha256:'a'.repeat(64)} };
  expect(validateRelease(release, region).revision).toBe(revision);
  expect(() => validateRelease({...release,region:'unknown'}, region)).toThrow();
  expect(() => validateRelease({...release,base:{...release.base,path:`/maps/other/${revision}/base/tilejson.json`}}, region)).toThrow();
  const tile = {tilejson:'3.0.0',scheme:'xyz',tileSize:512,bounds:region.bounds,minzoom:14,maxzoom:region.maxzoom,
    tiles:[`${ART_ORIGIN}/maps/${region.id}/${revision}/base/tiles/{z}/{x}/{y}`],attribution:region.attribution};
  expect(validateTileJSON(tile, revision, 'base', region).maxzoom).toBe(region.maxzoom);
  if (!region.focusBounds) {
    expect(() => validateRelease({...release,focus:release.base},region)).toThrow();
    expect(() => validateTileJSON({...tile,minzoom:17}, revision,'focus',region)).toThrow();
  }
});
const preview = {EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN:'http://review-mac.local:53211',
  EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION:'daegu-central',EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO:'1',
  PINPOP_NATIVE_BUILD_TARGET:'ios-local-demo'};
it('permits only a canonical fixed Mac LAN origin in the marked local iOS Release', () => {
  expect(artPreviewBuild(preview,true)).toEqual({origin:preview.EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN,start:'daegu-central'});
  expect(artPreviewRuntime(preview,'ios',false)).not.toBeNull();
  expect(readArtPreview({})).toBeNull();
  for (const origin of ['http://localhost:53211','http://127.0.0.1:53211','http://evil.test:53211',
    'https://review-mac.local:53211','http://review-mac.local','http://review-mac.local:53211/',
    'http://user@review-mac.local:53211','http://review-mac.local:53211?q=1','http://review-mac.local:53211/#x'])
    expect(() => readArtPreview({...preview,EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN:origin})).toThrow();
  expect(() => readArtPreview({...preview,EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION:'seongsu'})).toThrow();
  for (const override of [{PINPOP_NATIVE_BUILD_TARGET:undefined},{EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO:'0'},
    {EAS_BUILD:'true'},{EAS_BUILD_PROFILE:''},{EAS_BUILD_ID:'x'},{EXPO_OS:'android'}])
    expect(() => artPreviewBuild({...preview,...override},true)).toThrow();
  expect(() => artPreviewBuild(preview,false)).toThrow();
  expect(() => artPreviewRuntime(preview,'android',false)).toThrow();
  expect(() => artPreviewRuntime(preview,'ios',true)).toThrow();
  expect(() => artPreviewRuntime({...preview,EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO:undefined},'ios',false)).toThrow();
});

it.each(['busan-seomyeon-jeonpo','daegu-central'])('requires pinned source credits for %s and preserves Seongsu credits', (id) => {
  const busan = artRegion(id);
  expect(busan.attribution).toContain('Qian Shi et al.');
  expect(busan.attribution).toContain('CC BY 4.0');
  expect(artRegion('seongsu').attribution).toBe('© OpenStreetMap contributors · ODbL');
  const tile = {tilejson:'3.0.0',scheme:'xyz',tileSize:512,bounds:busan.bounds,minzoom:14,maxzoom:19,
    tiles:[`${ART_ORIGIN}/maps/${busan.id}/${revision}/base/tiles/{z}/{x}/{y}`],attribution:busan.attribution};
  expect(validateTileJSON(tile, revision, 'base', busan).attribution).toBe(busan.attribution);
  for (const attribution of ['© OpenStreetMap contributors · ODbL', 'arbitrary external credit'])
    expect(() => validateTileJSON({...tile,attribution}, revision, 'base', busan)).toThrow();
});

it('loads preview guards through the real Node require path used by Expo config', async () => {
  const childProcessModule = 'node:child_process', urlModule = 'node:url';
  const { execFileSync } = await import(childProcessModule);
  const { fileURLToPath } = await import(urlModule);
  const modulePath = fileURLToPath(new URL('./art-preview.js', import.meta.url));
  const env = { EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN: 'http://pinpop.local:8765',
    EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION: 'daegu-central',
    PINPOP_NATIVE_BUILD_TARGET: 'ios-local-demo', EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '1', EXPO_OS: 'ios' };
  const probe = "const m=require(process.argv[1]);console.log(JSON.stringify(m.artPreviewBuild(JSON.parse(process.argv[2]),true)))";
  expect(JSON.parse(execFileSync(process.execPath, ['-e', probe, modulePath, JSON.stringify(env)],
    { env: { PATH: process.env.PATH }, encoding: 'utf8' }))).toEqual({ origin: env.EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN, start: 'daegu-central' });
  expect(() => execFileSync(process.execPath, ['-e', probe, modulePath, JSON.stringify({...env, EAS_BUILD: '1'})],
    { env: { PATH: process.env.PATH }, stdio: 'pipe' })).toThrow();
});

it('keeps Seongsu until a completed Seoul master is available and then selects only Seoul', () => {
  const seongsu=artRegion('seongsu'), seoul=artRegion('seoul-city');
  expect(selectArtRegion(seongsu.bounds)?.id).toBe('seoul-city');
  expect(selectArtRegion(seongsu.bounds,[seongsu,{...seoul,available:false}])?.id).toBe('seongsu');
  expect(selectArtRegion(seongsu.bounds,[seongsu,{...seoul,available:true}])?.id).toBe('seoul-city');
  expect(selectArtRegion([126.90,37.50,126.91,37.51],[seongsu,{...seoul,available:false}])).toBeNull();
  expect(selectArtRegion([126.90,37.50,126.91,37.51],[seongsu,{...seoul,available:true}])?.id).toBe('seoul-city');
});

it('selects local or CDN explicitly without changing the closed metadata contract', () => {
  expect(artPreviewBuild({EXPO_PUBLIC_PINPOP_ART_SOURCE:'cdn', ...preview},true)).toBeNull();
  expect(artPreviewRuntime({EXPO_PUBLIC_PINPOP_ART_SOURCE:'cdn', ...preview},'android',true)).toBeNull();
  expect(readArtPreview({EXPO_PUBLIC_PINPOP_ART_SOURCE:'local', ...preview, EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION:''})?.start).toBe('seoul-city');
  expect(() => readArtPreview({EXPO_PUBLIC_PINPOP_ART_SOURCE:'local'})).toThrow('ART_PREVIEW_INVALID');
  for (const source of ['auto','LOCAL','https://other.test'])
    expect(() => readArtPreview({...preview,EXPO_PUBLIC_PINPOP_ART_SOURCE:source})).toThrow();
  expect(() => artPreviewBuild({...preview,EXPO_PUBLIC_PINPOP_ART_SOURCE:'local',EAS_BUILD:'1'},true)).toThrow();
  expect(() => artPreviewBuild({...preview,EXPO_PUBLIC_PINPOP_ART_SOURCE:'local'},false)).toThrow();
});

it('binds completed Seoul metadata to all source attribution credits', () => {
  const seoul=artRegion('seoul-city');
  expect(seoul.available).toBe(true);
  expect(seoul.attribution).toContain('Qian Shi et al.');
  expect(seoul.attribution).toContain('CC BY 4.0');
});
