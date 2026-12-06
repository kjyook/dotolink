/**
 * Metro resolves a static image import to a numeric asset id. Declared locally
 * because the generated `expo-env.d.ts` is not tracked and the tracked Expo
 * types cover stylesheets only.
 */
declare module '*.png' {
  const asset: number;
  export default asset;
}
