/**
 * Minimal ambient declarations so the shared test suite can read the canonical
 * contract fixtures from the repository without adding a dependency on
 * `@types/node`. The shared tsconfig uses lib ES2022 only, so the `URL` global
 * and `import.meta.url` used by the tests are declared here as well. Consumer
 * packages never include this file: it is not imported by the public surface.
 */
declare module "node:fs" {
  export function readFileSync(path: URL | string, options: { readonly encoding: "utf8" }): string;
  export function readdirSync(path: URL | string): string[];
}

interface ImportMeta {
  readonly url: string;
}

declare class URL {
  constructor(url: string, base?: string | URL);
  readonly href: string;
  toString(): string;
}
