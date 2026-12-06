/** One visible-resource flight and at most one trailing read per trigger batch. */
export class CommunicationReadFlight {
  private generation = 0;
  private active: {
    key: string;
    controller: AbortController;
    promise: Promise<void>;
    queued: boolean;
    trailing: boolean;
  } | null = null;

  cancel() {
    this.generation++;
    this.active?.controller.abort();
    this.active = null;
  }
  run(
    key: string,
    visible: () => boolean,
    read: (signal: AbortSignal) => Promise<void>,
  ): Promise<void> {
    if (!visible()) return Promise.resolve();
    if (this.active?.key === key) {
      if (!this.active.trailing) this.active.queued = true;
      return this.active.promise;
    }
    this.cancel();
    const generation = this.generation;
    const controller = new AbortController();
    const flight = { key, controller, promise: Promise.resolve(), queued: false, trailing: false };
    const current = () => generation === this.generation && !controller.signal.aborted && visible();
    flight.promise = (async () => {
      await read(controller.signal);
      if (current() && flight.queued) {
        flight.queued = false;
        flight.trailing = true;
        await read(controller.signal);
      }
    })().finally(() => {
      if (this.active === flight) this.active = null;
    });
    this.active = flight;
    return flight.promise;
  }
}
