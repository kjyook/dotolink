/** Test-only Node surfaces for the fixed-source synthetic integration; no runtime dependency. */
declare module 'node:child_process' {
  export function execFileSync(command: string, args: readonly string[], options: {cwd: string; encoding: 'utf8'}): string;
}
declare module 'node:fs' {
  export interface Stats { readonly mtimeMs: number; }
}
