declare function imageObservation(metadata: unknown, rendered: unknown, expectedHash: string, fetched: unknown): {
 readonly id: string; readonly width: number; readonly height: number; readonly bytes: number; readonly sha256: string;
};
export = imageObservation;
