// Test-host APIs only; do not add Node globals to the Native runtime compiler.
declare module 'node:fs/promises' {
  export function readFile(path: string): Promise<Uint8Array>;
  export function readFile(path: string, encoding: 'utf8'): Promise<string>;
  export function mkdtemp(prefix: string): Promise<string>;
  export function realpath(path: string): Promise<string>;
  export function rm(
    path: string,
    options: { recursive?: boolean; force?: boolean },
  ): Promise<void>;
}
declare module 'node:os' {
  export function tmpdir(): string;
}
declare module 'node:path' {
  export function resolve(...paths: string[]): string;
}
declare module 'node:url' {
  export function fileURLToPath(url: URL | string): string;
}
declare module 'node:http' {
  export interface IncomingMessage {
    readonly method?: string;
    readonly url?: string;
  }
  export interface ServerResponse {
    writeHead(status: number, headers: Record<string, string | number>): void;
    end(body?: Uint8Array | string): void;
  }
  export interface Server {
    listen(port: number, host: string, callback: () => void): void;
    address(): { readonly port: number } | string | null;
    close(callback: () => void): void;
    closeAllConnections(): void;
  }
  export function createServer(
    handler: (request: IncomingMessage, response: ServerResponse) => void,
  ): Server;
}
declare module 'node:buffer' {
  export const Buffer: { from(value: Uint8Array): Uint8Array };
}
