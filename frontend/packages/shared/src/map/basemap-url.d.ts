/**
 * The shared tsconfig uses lib ES2022 only, so the ambient `URL` declared in
 * `src/extraction/node-fs.d.ts` is the single global declaration in this
 * package and it exposes just the members the extraction tests need. The
 * MapTiler style URL builder percent-encodes the public key through the
 * standard URL API, so the missing `searchParams` member is merged in here
 * instead of re-declaring the global class. Consumer packages never include
 * this file: it is ambient and is not imported by the public surface, and both
 * Web and Native already type `URL` from their own DOM/React Native libs.
 */
interface URL {
  readonly searchParams: {
    set(name: string, value: string): void;
  };
}
