// Frozen v2 monetary contract; never project its home into live state.
import { decodeMyHomeJson, readMyHomeRequestId } from "../../my-home-customization/historical-v2";
import { asciiId, exact, integer, weekStart, dayStart } from "./validation";

// Request readers validate syntax, not current business state. Unknown IDs/versions must
// reach the server's terminal business decision (and receipt), never become a silent default.
export interface MyHomeAttendanceRequest { readonly requestId: string }
export interface MyHomePurchaseRequest {
  readonly requestId: string; readonly itemId: string; readonly catalogVersion: string;
  readonly offerVersion: string; readonly expectedPrice: number;
}
export interface MyHomeQuestClaimRequest {
  readonly requestId: string; readonly questId: string; readonly periodKey: string; readonly economyVersion: string;
}
export const readMyHomeAttendanceRequest = (value: unknown): MyHomeAttendanceRequest => {
  const r = exact(value, ["requestId"]);
  return Object.freeze({ requestId: readMyHomeRequestId(r["requestId"]) });
};
export const readMyHomePurchaseRequest = (value: unknown): MyHomePurchaseRequest => {
  const r = exact(value, ["requestId", "itemId", "catalogVersion", "offerVersion", "expectedPrice"]);
  return Object.freeze({ requestId: readMyHomeRequestId(r["requestId"]), itemId: asciiId(r["itemId"]),
    catalogVersion: asciiId(r["catalogVersion"]), offerVersion: asciiId(r["offerVersion"]),
    expectedPrice: integer(r["expectedPrice"]) });
};
export const readMyHomeQuestClaimRequest = (value: unknown): MyHomeQuestClaimRequest => {
  const r = exact(value, ["requestId", "questId", "periodKey", "economyVersion"]);
  return Object.freeze({ requestId: readMyHomeRequestId(r["requestId"]), questId: asciiId(r["questId"]),
    periodKey: r["periodKey"] === "once" ? "once" : (typeof r["questId"] === "string" && r["questId"].startsWith("daily.") ? dayStart(r["periodKey"]) : weekStart(r["periodKey"])),
    economyVersion: asciiId(r["economyVersion"]) });
};
export const parseMyHomeAttendanceRequest = (bytes: Uint8Array) => readMyHomeAttendanceRequest(decodeMyHomeJson(bytes));
export const parseMyHomePurchaseRequest = (bytes: Uint8Array) => readMyHomePurchaseRequest(decodeMyHomeJson(bytes));
export const parseMyHomeQuestClaimRequest = (bytes: Uint8Array) => readMyHomeQuestClaimRequest(decodeMyHomeJson(bytes));
