/**
 * Minimal ambient declaration so the quality suite can recompute the tracked asset digests
 * without adding a dependency on `@types/node`, mirroring `../extraction/node-fs.d.ts`. Only the
 * exact surface the tests use is declared. Consumer packages never include this file: it is not
 * imported by the public surface.
 */
declare module "node:crypto" {
  export interface Hash {
    update(data: string, inputEncoding: "utf8"): Hash;
    digest(encoding: "hex"): string;
  }

  export function createHash(algorithm: "sha256"): Hash;
}
