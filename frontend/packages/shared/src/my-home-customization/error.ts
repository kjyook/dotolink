export class MyHomeContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "MyHomeContractViolation";
  }
}
export class MyHomeUnsupportedCatalog extends MyHomeContractViolation {
  constructor() {
    super("Unsupported my-home catalog version");
    this.name = "MyHomeUnsupportedCatalog";
  }
}
