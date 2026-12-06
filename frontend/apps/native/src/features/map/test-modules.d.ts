/**
 * Test-only module shapes. The Native package ships no Node type package and no
 * `@types/react-dom`, so the two module forms the map tests use are declared
 * here instead of changing the package manifest, which PP-44 R1/AC10 forbid.
 */
declare module 'react-dom/server' {
  export function renderToStaticMarkup(element: unknown): string;
}

/**
 * Substituted for `react-native` inside the map seam test. It is the app's own
 * dependency and ships no type package; the test only needs the module to
 * resolve, since every typed prop comes from the real `react-native` surface.
 */
declare module 'react-native-web';

declare module 'node:fs' {
  export interface Stats {
    readonly size: number;
  }

  export function readFileSync(path: URL | string): Uint8Array;
  export function readFileSync(path: URL | string, encoding: 'utf8'): string;
  export function readdirSync(path: URL | string): string[];
  export function statSync(path: URL | string): Stats;
}

declare module 'node:crypto' {
  export interface Hash {
    update(data: Uint8Array): Hash;
    digest(encoding: 'hex'): string;
  }

  export function createHash(algorithm: 'sha256'): Hash;
}

/** Vite inlines an asset import with `?inline` as a base64 data URL. */
declare module '*.png?inline' {
  const dataUrl: string;
  export default dataUrl;
}
