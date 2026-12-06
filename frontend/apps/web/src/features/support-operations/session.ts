import type { WebCommunicationPort } from '../auth';
import { WebOperatorController } from './model';
type State = Readonly<{ model: WebOperatorController | null; preparing: boolean; error: boolean }>;
const initial = (): State => ({ model: null, preparing: false, error: false });
export class WebOperatorSession {
  private state = initial();
  private readonly listeners = new Set<() => void>();
  private generation = 0;
  private port: WebCommunicationPort | null = null;
  private ready = false;
  private visible = false;
  private foreground = false;
  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  private publish(patch: Partial<State>) {
    this.state = { ...this.state, ...patch };
    for (const listener of this.listeners) listener();
  }
  setContext(
    port: WebCommunicationPort | null,
    ready: boolean,
    visible: boolean,
    foreground: boolean,
  ) {
    this.port = port;
    this.ready = ready;
    this.visible = visible;
    this.foreground = foreground;
    const model = this.state.model;
    if (model && !port?.checkOwner(model.owner)) {
      this.clear();
      return;
    }
    if (!ready || !visible) {
      this.generation++;
      model?.setVisible(false);
      if (!ready) model?.retention.setAuthority(false, false);
      if (this.state.preparing) this.publish({ preparing: false });
      return;
    }
    if (model) model.setVisible(foreground);
    else if (!this.state.preparing && !this.state.error) this.retry();
  }
  retry = () => {
    const port = this.port;
    if (!port || !this.ready || !this.visible || this.state.preparing) return;
    const existing = this.state.model;
    if (existing && port.checkOwner(existing.owner)) {
      existing.setVisible(this.foreground);
      void existing.refresh();
      return;
    }
    existing?.dispose();
    const generation = ++this.generation;
    this.publish({ model: null, preparing: true, error: false });
    void port.prepare().then(
      (owner) => {
        if (generation !== this.generation || !this.visible || !this.ready) return;
        if (owner === null || port.currentOwner() !== owner) {
          this.publish({ preparing: false, error: true });
          return;
        }
        const model = new WebOperatorController(port, owner);
        this.publish({ model, preparing: false, error: false });
        model.setVisible(this.foreground);
      },
      () => {
        if (generation === this.generation && this.visible && this.ready)
          this.publish({ preparing: false, error: true });
      },
    );
  };
  refresh() {
    if (this.ready && this.visible && this.foreground) {
      void this.state.model?.refresh();
      void this.state.model?.retention.refresh();
    }
  }
  shouldWarn() {
    const model = this.state.model;
    return model?.owns() && (model.dirty() || model.locked() || model.photos.locked() ||
      model.retention.dirty() || model.retention.locked());
  }
  clear = () => {
    this.generation++;
    this.state.model?.dispose();
    this.state = initial();
    for (const listener of this.listeners) listener();
  };
  dispose() {
    this.generation++;
    this.state.model?.dispose();
    this.state = initial();
    this.listeners.clear();
  }
}
