import { lstat, readFile, readdir, realpath } from 'node:fs/promises';
import { basename, extname, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const webRoot = fileURLToPath(new URL('../', import.meta.url));
const outputRoot = join(webRoot, 'out');
const publicFallback = join(webRoot, 'public', 'auth', 'kakao', 'native');
const outputFallback = join(outputRoot, 'auth', 'kakao', 'native');
const expectedPages = new Set([
  '/',
  '/announcements',
  '/ops/support',
  '/ops/places',
  '/archive',
  '/archive/__pinpop-detail-shell__',
  '/me',
  '/place-candidate-selection',
  '/queue',
  '/url-preview',
]);
const expectedAppPathRoutes = new Map([
  ['/_global-error/page', '/_global-error'],
  ['/_not-found/page', '/_not-found'],
  ['/announcements/page', '/announcements'],
  ['/ops/support/page', '/ops/support'],
  ['/ops/places/page', '/ops/places'],
  ['/archive/page', '/archive'],
  ['/archive/[cardId]/page', '/archive/[cardId]'],
  ['/favicon.ico/route', '/favicon.ico'],
  ['/me/page', '/me'],
  ['/page', '/'],
  ['/place-candidate-selection/page', '/place-candidate-selection'],
  ['/queue/page', '/queue'],
  ['/url-preview/page', '/url-preview'],
]);
const failures = [];

function fail(rule, file) {
  failures.push(`${rule}: ${relative(webRoot, file) || '.'}`);
}

async function filesBelow(root) {
  const result = [];
  const visit = async (directory) => {
    for (const entry of await readdir(directory, { withFileTypes: true })) {
      const path = join(directory, entry.name);
      if (entry.isSymbolicLink()) {
        fail('symbolic-link-forbidden', path);
      } else if (entry.isDirectory()) {
        await visit(path);
      } else if (entry.isFile()) {
        result.push(path);
      }
    }
  };
  await visit(root);
  return result;
}

function routeForHtml(file) {
  const path = relative(outputRoot, file).split(sep).join('/');
  if (path === 'index.html') return '/';
  if (path.endsWith('/index.html')) return `/${path.slice(0, -'/index.html'.length)}`;
  return `/${path.slice(0, -'.html'.length)}`;
}

async function auditAppPathRoutes() {
  const manifest = join(webRoot, '.next', 'app-path-routes-manifest.json');
  let value;
  try {
    value = JSON.parse(await readFile(manifest, 'utf8'));
  } catch {
    fail('app-path-route-inventory-invalid-or-missing', manifest);
    return;
  }
  if (value === null || typeof value !== 'object' || Array.isArray(value)) {
    fail('app-path-route-inventory-invalid-or-missing', manifest);
    return;
  }
  const actual = new Map(Object.entries(value));
  if (
    actual.size !== expectedAppPathRoutes.size ||
    [...expectedAppPathRoutes].some(([route, pathname]) => actual.get(route) !== pathname)
  ) {
    fail('app-path-route-inventory-drift', manifest);
  }
}

// The config-source exception never extends to the production config or route table.
const requiredServerFiles = JSON.parse(
  await readFile(join(webRoot, '.next', 'required-server-files.json'), 'utf8'),
);
if (
  requiredServerFiles.config.output !== 'export' ||
  requiredServerFiles.config.rewrites !== undefined
) {
  fail('production-static-config-drift', join(webRoot, '.next', 'required-server-files.json'));
}
const routes = JSON.parse(await readFile(join(webRoot, '.next', 'routes-manifest.json'), 'utf8'));
const rewrites = Array.isArray(routes.rewrites)
  ? routes.rewrites
  : Object.values(routes.rewrites ?? {}).flat();
if (rewrites.length !== 0)
  fail('production-rewrite-forbidden', join(webRoot, '.next', 'routes-manifest.json'));

const outputRealPath = await realpath(outputRoot);
if (outputRealPath !== outputRoot) fail('output-root-must-be-canonical', outputRoot);
const outputFiles = await filesBelow(outputRoot);
await auditAppPathRoutes();

const clientMiddlewareManifests = outputFiles.filter(
  (file) => basename(file).toLowerCase() === '_clientmiddlewaremanifest.js',
);
if (clientMiddlewareManifests.length !== 1) {
  fail('client-middleware-manifest-inventory-drift', outputRoot);
} else if (
  (await readFile(clientMiddlewareManifests[0], 'utf8')) !==
  'self.__MIDDLEWARE_MATCHERS = [];self.__MIDDLEWARE_MATCHERS_CB && self.__MIDDLEWARE_MATCHERS_CB()'
) {
  fail('client-middleware-matchers-must-be-empty', clientMiddlewareManifests[0]);
}

const actualPages = new Set(
  outputFiles
    .filter((file) => extname(file) === '.html')
    .map(routeForHtml)
    .filter((route) => route !== '/404' && route !== '/_not-found'),
);
for (const route of expectedPages) {
  if (!actualPages.has(route)) {
    fail('expected-static-route-missing', join(outputRoot, route.slice(1)));
  }
}
for (const route of actualPages) {
  if (/^\/legal\/(terms|privacy)\/[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(route)) {
    const path = route.slice(1) + '.html';
    try {
      if (
        !(await readFile(join(webRoot, 'public', path))).equals(
          await readFile(join(outputRoot, path)),
        )
      )
        fail('legal-document-byte-drift', join(outputRoot, path));
    } catch {
      fail('legal-document-source-missing', join(outputRoot, path));
    }
    continue;
  }
  if (!expectedPages.has(route)) fail('unexpected-static-route', join(outputRoot, route.slice(1)));
}

const emittedDetailPages = [...actualPages].filter((route) => route.startsWith('/archive/'));
if (
  emittedDetailPages.length !== 1 ||
  emittedDetailPages[0] !== '/archive/__pinpop-detail-shell__'
) {
  fail('detail-shell-inventory-drift', join(outputRoot, 'archive'));
}

for (const file of outputFiles) {
  const path = `/${relative(outputRoot, file).split(sep).join('/')}`;
  const pathSegments = path.toLowerCase().split('/');
  const name = basename(file).toLowerCase();
  if (path === '/api' || path.startsWith('/api/')) fail('api-artifact-forbidden', file);
  if (
    pathSegments.includes('server') ||
    name.endsWith('.nft.json') ||
    name === 'functions-config-manifest.json' ||
    name === 'middleware-build-manifest.js' ||
    name === 'required-server-files.js' ||
    name === 'required-server-files.json' ||
    name.includes('middleware-manifest') ||
    (name.includes('middlewaremanifest') && name !== '_clientmiddlewaremanifest.js') ||
    name.includes('functions-manifest') ||
    name.includes('server-reference-manifest')
  ) {
    fail('request-time-server-artifact-forbidden', file);
  }
}

const sourceFallbackBytes = await readFile(publicFallback);
const outputFallbackBytes = await readFile(outputFallback);
if (!sourceFallbackBytes.equals(outputFallbackBytes))
  fail('native-fallback-byte-drift', outputFallback);
const fallbackText = outputFallbackBytes.toString('utf8');
if (/<script|analytics|location\.|window\.|document\./i.test(fallbackText)) {
  fail('native-fallback-active-content-forbidden', outputFallback);
}

const productionSourceRoots = [join(webRoot, 'src'), join(webRoot, 'public')];
const productionFiles = (
  await Promise.all(productionSourceRoots.map((root) => filesBelow(root)))
).flat();
productionFiles.push(
  join(webRoot, 'next.config.ts'),
  join(webRoot, 'package.json'),
  join(webRoot, 'README.md'),
);
const forbidden = [
  ['removed-upstream-env', ['PINPOP', 'API_UPSTREAM_ORIGIN'].join('_')],
  ['removed-place-env', ['PINPOP', 'BACKEND_BASE_URL'].join('_')],
  ['removed-web-origin-env', ['PINPOP', 'WEB_PUBLIC_ORIGIN'].join('_')],
  ['configured-backend-origin', ['http://127.0.0.1', '8080'].join(':')],
  ['callback-query-wire', ['?', 'auth='].join('')],
  ['provider-code-query-wire', ['?', 'code='].join('')],
  ['provider-code-query-continuation-wire', ['&', 'code='].join('')],
  ['provider-state-query-wire', ['?', 'state='].join('')],
  ['provider-state-query-continuation-wire', ['&', 'state='].join('')],
  ['provider-code-fixture', ['private-provider', 'code'].join('-')],
  ['provider-state-fixture', ['private-oauth', 'state'].join('-')],
  ['credential-like-fixture', ['cGlucG9wLWZpeHR1cmUtc2lnbnVw', 'AAAAAAAAAAAAAAA'].join('')],
];
const emittedOnlyForbidden = [
  [
    'development-save-proof-fixture',
    ['ppsp1', 'dev', 'AAAAAAAAAAAAAAAA', 'AAAAAAAAAAAAAAAAAAAAAAA'].join('.'),
  ],
  ['development-source-credential-fixture', ['Pin', 'Pop', '123'].join('')],
  ['development-source-query-fixture', ['fixture', '=1'].join('')],
];
// These names configure Next's development server only. They remain forbidden
// in all other source files and in every emitted production byte below.
const developmentSourceExceptions = new Map([
  ['next.config.ts', new Set(['removed-upstream-env', 'removed-place-env', 'configured-backend-origin'])],
  ['.env.example', new Set(['removed-upstream-env'])],
]);

for (const file of productionFiles) {
  if (/\.(?:test|spec)\.[cm]?[jt]sx?$/.test(file)) continue;
  const entry = await lstat(file);
  if (!entry.isFile()) continue;
  const sourcePath = relative(webRoot, file).split(sep).join('/');
  if (/^src\/app\/(?:.*\/)?route\.[cm]?[jt]sx?$/.test(sourcePath)) {
    fail('route-handler-source-forbidden', file);
  }
  const text = await readFile(file, 'utf8');
  for (const [rule, marker] of forbidden) {
    if (developmentSourceExceptions.get(sourcePath)?.has(rule)) continue;
    if (text.includes(marker)) fail(rule, file);
  }
  if (
    /\bexport\s+const\s+runtime\b/.test(text) ||
    (sourcePath !== 'next.config.ts' && /\brewrites\s*\(/.test(text))
  ) {
    fail('next-runtime-capability-forbidden', file);
  }
}
for (const file of outputFiles) {
  const bytes = await readFile(file);
  for (const [rule, marker] of [...forbidden, ...emittedOnlyForbidden]) {
    if (bytes.includes(Buffer.from(marker))) fail(rule, file);
  }
}

const removedHandlers = [
  ['src', 'app', 'api', 'v1', 'auth', 'kakao', 'callback', 'route.ts'],
  ['src', 'app', 'api', 'v1', 'place-candidate-resolutions', 'route.ts'],
  ['src', 'app', 'api', 'v1', 'saved-place-cards', 'batch', 'route.ts'],
  ['src', 'app', 'api', 'v1', 'saved-place-cards', 'route.ts'],
  ['src', 'app', 'auth', 'kakao', 'native', 'route.ts'],
];
for (const parts of removedHandlers) {
  const path = join(webRoot, ...parts);
  try {
    await lstat(path);
    fail('removed-route-handler-present', path);
  } catch (error) {
    if (error?.code !== 'ENOENT') throw error;
  }
}

if (failures.length > 0) {
  for (const failure of failures) process.stderr.write(`${failure}\n`);
  process.exitCode = 1;
} else {
  process.stdout.write('static export contract: pass\n');
}
