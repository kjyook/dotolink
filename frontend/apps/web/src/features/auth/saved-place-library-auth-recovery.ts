export class SavedPlaceLibraryAuthRecoveryAuthority {
  private active: {
    readonly principalEpoch: number;
    readonly result: Promise<boolean>;
  } | null = null;

  run(principalEpoch: number, recover: () => Promise<boolean>): Promise<boolean> {
    if (this.active !== null) {
      return this.active.principalEpoch === principalEpoch
        ? this.active.result
        : Promise.resolve(false);
    }

    const attempt = {
      principalEpoch,
      result: Promise.resolve(false) as Promise<boolean>,
    };
    attempt.result = recover().finally(() => {
      if (this.active === attempt) this.active = null;
    });
    this.active = attempt;
    return attempt.result;
  }
}
