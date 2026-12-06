import type { WebCommunicationPort } from '../auth';
import { WebSupportController, type WebSupportPort } from './model';

type SessionState = Readonly<{
  model: WebSupportController | null;
  preparing: boolean;
  preparationOpen: boolean;
  preparationError: boolean;
}>;
const initial = (): SessionState => ({
  model: null,
  preparing: false,
  preparationOpen: false,
  preparationError: false,
});
/** App-root reservoir and explicit opening lifecycle; no network during construction/context updates. */
export class WebSupportSession {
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
  private publish(patch: Partial<SessionState>) {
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
      if (!visible) model?.close();
      model?.setPresented(false);
      if (this.state.preparing || this.state.preparationOpen || this.state.preparationError)
        this.publish({ preparing: false, preparationOpen: false, preparationError: false });
    } else model?.setPresented(foreground);
  }
  open = () => {
    const port = this.port;
    if (!port || !this.ready || !this.visible) return;
    const existing = this.state.model;
    if (existing && port.checkOwner(existing.owner)) {
      existing.setPresented(this.foreground);
      existing.open();
      return;
    }
    if (this.state.preparing) return;
    existing?.dispose();
    const generation = ++this.generation;
    this.publish({ model: null, preparing: true, preparationOpen: true, preparationError: false });
    void port.prepare().then(
      (owner) => {
        if (generation !== this.generation || !this.ready || !this.visible) return;
        if (owner === null || port.currentOwner() !== owner) {
          this.publish({ preparing: false, preparationError: true });
          return;
        }
        const supportPort: WebSupportPort = {
          ...port,
          now: () => Date.now(),
          diagnostics: () => ({
            platform: 'WEB',
            appVersion: null,
            buildVersion: null,
            osMajor: null,
            screen: 'MY_PAGE',
          }),
        };
        const model = new WebSupportController(supportPort, owner);
        model.setPresented(this.foreground);
        model.open();
        this.publish({ model, preparing: false, preparationOpen: false, preparationError: false });
      },
      () => {
        if (generation === this.generation && this.visible && this.ready)
          this.publish({ preparing: false, preparationError: true });
      },
    );
  };
  closePreparation = () => {
    this.generation++;
    this.publish({ preparing: false, preparationOpen: false, preparationError: false });
  };
  refresh() {
    if (this.ready && this.visible && this.foreground) void this.state.model?.refresh();
  }
  shouldWarn() {
    const model = this.state.model;
    return model?.owns() && (model.dirty() || model.locked());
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
