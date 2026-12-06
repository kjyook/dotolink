/** Test-only Node overloads for auditing inert canonical PNG witnesses. */
declare module "node:crypto" {
  export interface Hash {
    update(data: string): Hash;
    update(data: Uint8Array): Hash;
  }
}

declare module "node:fs" {
  export interface Stats {
    isFile(): boolean;
    isSymbolicLink(): boolean;
  }

  export function lstatSync(path: URL | string): Stats;
}

declare module "node:zlib" {
  export function inflateSync(data: Uint8Array): Uint8Array;
}

declare module "node:child_process" {
  export function execFileSync(
    executable: string,
    arguments_: readonly string[],
    options: { readonly encoding: "utf8" },
  ): string;
}

declare module "node:url" {
  export function fileURLToPath(url: URL): string;
}

declare const process: {
  readonly execPath: string;
};
