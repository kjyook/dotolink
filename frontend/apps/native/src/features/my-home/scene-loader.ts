import type { MyHomeSelection } from '@pinpop/shared/my-home-customization';

export interface PreparedHomeScene<T> {
  readonly selection: MyHomeSelection;
  readonly value: T;
  readonly generation: number;
}
/** One preparing scene, one rendered scene, and a replaceable metadata-only desired selection. */
export class MyHomeSceneLoader<T> {
  private generation = 0;
  private desired: MyHomeSelection | null = null;
  private current: PreparedHomeScene<T> | null = null;
  private next: PreparedHomeScene<T> | null = null;
  private loading = false;
  private active = true;
  private disposed = false;
  constructor(
    private readonly prepare: (selection: MyHomeSelection, generation: number) => Promise<T>,
    private readonly release: (value: T) => void,
    private readonly present: (scene: PreparedHomeScene<T> | null) => void,
    private readonly status: (ready: boolean, failed: boolean) => void,
  ) {}
  select(selection: MyHomeSelection) {
    if (this.disposed) return;
    this.desired = selection;
    this.generation++;
    this.status(false, false);
    this.pump();
  }
  setActive(active: boolean) {
    if (this.active === active || this.disposed) return;
    this.active = active;
    this.generation++;
    if (!active) {
      this.status(false, false);
      // An already decoded next scene is released after its React commit. In-flight native
      // loadAsync has no cancellation API; its late result is released without presentation.
    } else this.pump();
  }
  commit(generation: number | null) {
    if (this.disposed || !this.next) return;
    if (this.next.generation !== generation) {
      // A stale candidate was replaced by the previous committed scene. Only
      // now may its native images be released without freeing a displayed ref.
      if (generation !== (this.current?.generation ?? null)) return;
      this.release(this.next.value);
      this.next = null;
      this.pump();
      return;
    }
    if (generation !== this.generation || !this.active) {
      // React may have committed a prepared scene after a newer selection.
      // Restore the previous scene before paint and wait for that commit to release.
      this.present(this.current);
      return;
    }
    if (this.current) this.release(this.current.value);
    this.current = this.next;
    this.next = null;
    this.status(true, false);
    this.pump();
  }
  private pump() {
    if (this.disposed || !this.active || this.loading || this.next || !this.desired) return;
    if (this.current && JSON.stringify(this.current.selection) === JSON.stringify(this.desired)) {
      this.current = { ...this.current, generation: this.generation };
      this.status(true, false);
      return;
    }
    this.loading = true;
    const generation = this.generation;
    const selection = this.desired;
    void this.prepare(selection, generation).then(
      (value) => {
        this.loading = false;
        if (this.disposed || !this.active || generation !== this.generation) {
          this.release(value);
          this.pump();
          return;
        }
        this.next = { selection, value, generation };
        this.present(this.next);
        // No new preparation starts until React replaces the old displayed reference.
      },
      () => {
        this.loading = false;
        if (this.disposed || !this.active) return;
        if (generation !== this.generation) {
          this.pump();
          return;
        }
        this.status(false, true);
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
    this.current = null;
    this.next = null;
  }
}
