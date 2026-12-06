/** Test-only byte overload for canonical fixture reads. */
declare module "node:fs" {
  export function readFileSync(path: URL | string): Uint8Array;
}
