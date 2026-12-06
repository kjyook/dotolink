export type TextureSource = { readonly key: string } & (
  | { readonly kind?: 'bundled'; readonly module: number; readonly uri?: string }
  | { readonly kind: 'verified'; readonly uri: string; readonly retain: () => () => void }
);
export interface PreparedTexture<T> {
  readonly source: TextureSource;
  readonly generation: number;
  readonly value: T;
}

/** One committed texture, one candidate, and a replaceable metadata-only intent. */
export class SquirrelTextureLoader<T> {
  private generation = 0;
  private desired: TextureSource | null = null;
  private current: PreparedTexture<T> | null = null;
  private next: PreparedTexture<T> | null = null;
  private loading = false;
  private disposed = false;
  constructor(
    private readonly prepare: (source: TextureSource) => Promise<T>,
    private readonly release: (value: T) => void,
    private readonly present: (value: PreparedTexture<T> | null) => void,
    private readonly failed: () => void,
  ) {}
  select(source: TextureSource) {
    if (this.disposed || this.desired?.key === source.key) return;
    this.desired = source;
    this.generation++;
    this.pump();
  }
  commit(generation: number | null) {
    if (this.disposed || !this.next) return;
    if (this.next.generation !== generation) {
      if (generation !== (this.current?.generation ?? null)) return;
      this.release(this.next.value);
      this.next = null;
      this.pump();
      return;
    }
    if (generation !== this.generation) {
      this.present(this.current);
      return;
    }
    if (this.current) this.release(this.current.value);
    this.current = this.next;
    this.next = null;
    this.pump();
  }
  private pump() {
    if (
      this.disposed ||
      this.loading ||
      this.next ||
      !this.desired ||
      this.current?.source.key === this.desired.key
    )
      return;
    const generation = this.generation,
      source = this.desired;
    this.loading = true;
    void this.prepare(source).then(
      (value) => {
        this.loading = false;
        if (this.disposed || generation !== this.generation) {
          this.release(value);
          this.pump();
          return;
        }
        this.next = { source, generation, value };
        this.present(this.next);
      },
      () => {
        this.loading = false;
        if (this.disposed) return;
        if (generation !== this.generation) this.pump();
        else this.failed();
      },
    );
  }
  dispose() {
    if (this.disposed) return;
    this.disposed = true;
    this.generation++;
    this.desired = null;
    if (this.current) this.release(this.current.value);
    if (this.next) this.release(this.next.value);
    this.current = this.next = null;
  }
}
