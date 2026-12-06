'use strict';
// Shared Node/Metro implementation: Expo evaluates app.config imports with Node.
const catalog = require('../../../../assets/regional-vector/illustrated-regions/catalog.json');
function readArtPreview(env) {
  const source = env.EXPO_PUBLIC_PINPOP_ART_SOURCE;
  if (source !== undefined && source !== '' && !['cdn', 'local'].includes(source)) throw new Error('ART_PREVIEW_INVALID');
  // Explicit CDN wins over dormant local settings; legacy preview callers remain supported.
  if (source === 'cdn') return null;
  const raw = env.EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN;
  const start = env.EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION;
  if (source !== 'local' && !raw && !start) return null;
  try {
    const url = new URL(raw);
    if (url.origin !== raw || url.protocol !== 'http:' || !url.port ||
        !/^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.local$/.test(url.hostname) ||
        url.pathname !== '/' || url.search || url.hash || url.username || url.password)
      throw new Error();
    const id = start || (source === 'local' ? 'seoul-city' : 'busan-seomyeon-jeonpo');
    if (id === 'seongsu' || !catalog.some((region) => region.id === id)) throw new Error();
    return { origin: url.origin, start: id };
  } catch { throw new Error('ART_PREVIEW_INVALID'); }
}
function artPreviewBuild(env, release) {
  const preview = readArtPreview(env);
  if (preview && (!release || env.PINPOP_NATIVE_BUILD_TARGET !== 'ios-local-demo' ||
      env.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO !== '1' ||
      [env.EAS_BUILD, env.EAS_BUILD_PROFILE, env.EAS_BUILD_ID].some((v) => v !== undefined) ||
      (env.EXPO_OS !== undefined && env.EXPO_OS !== 'ios'))) throw new Error('ART_PREVIEW_INVALID');
  return preview;
}
function artPreviewRuntime(env, platform, dev) {
  const preview = readArtPreview(env);
  if (preview && (platform !== 'ios' || dev || env.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO !== '1'))
    throw new Error('ART_PREVIEW_INVALID');
  return preview;
}

module.exports = { readArtPreview, artPreviewBuild, artPreviewRuntime };
