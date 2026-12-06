/* Build tools and application runtime consume the same pure policy without loading UI exports. */
function effectivePlaceProfile(explicit, quality) {
  if (explicit === undefined || explicit === '') return quality === 'true' ? 'QUALITY_V2' : 'LEGACY_V1';
  if (explicit === 'NAVER_V1') return 'NAVER_V1';
  throw new Error('Invalid place profile');
}
module.exports = {effectivePlaceProfile};
