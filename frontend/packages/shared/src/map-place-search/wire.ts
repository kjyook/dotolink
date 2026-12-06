import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";
import { decodeSavedPlaceContractJson } from "../saved-place-visit/contract";

export class MapPlaceContractViolation extends Error {
  constructor() { super("Invalid map place contract"); this.name = "MapPlaceContractViolation"; }
}
export function invalidMapPlace(): never { throw new MapPlaceContractViolation(); }
export function mapExact(value: unknown, keys: readonly string[]): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return invalidMapPlace();
  const row = value as Record<string, unknown>;
  if (Object.keys(row).length !== keys.length || keys.some(k=>!Object.hasOwn(row,k))) return invalidMapPlace();
  return row;
}
export function mapText(value: unknown, cap: number): string {
  if (typeof value !== "string" || !value.trim() || !isWellFormedUnicode(value)
    || /[\u0000-\u001f\u007f-\u009f]/u.test(value) || utf8ByteLength(value)>cap) return invalidMapPlace();
  return value;
}
export function mapUuid(value: unknown): string {
  return typeof value === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/u.test(value)
    ? value : invalidMapPlace();
}
export function mapNumber(value: unknown, minimum: number, maximum: number): number {
  return typeof value === "number" && Number.isFinite(value) && value>=minimum && value<=maximum ? value : invalidMapPlace();
}
export function mapTimestamp(value: unknown): string {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/u.test(value)) return invalidMapPlace();
  const time=Date.parse(value);
  return Number.isFinite(time) && time>=0 && new Date(time).toISOString().slice(0,19)===value.slice(0,19)
    ? value : invalidMapPlace();
}
export function mapBytes(bytes: Uint8Array, cap: number): unknown { return decodeSavedPlaceContractJson(bytes,cap); }
export function mapCap(value: unknown, cap: number): void {
  if (utf8ByteLength(JSON.stringify(value))>cap) return invalidMapPlace();
}
export function mapProof(value: unknown): string { return mapText(value,32_768); }
export function mapProblem<C extends Readonly<Record<string,readonly [number,boolean]>>>(value: unknown, kind: "search"|"save", codes: C) {
  const row=mapExact(value,["type","title","status","code","retryable"]); mapCap(value,4096);
  const rule=typeof row.code==="string" && Object.hasOwn(codes,row.code)?codes[row.code]:undefined;
  if (!rule || row.type!==`https://pinpop.example/problems/map-place-${kind}` || row.title!==`Map place ${kind} failed`
    || row.status!==rule[0] || row.retryable!==rule[1]) return invalidMapPlace();
  return {type:row.type as string,title:row.title as string,status:rule[0],code:row.code as keyof C & string,retryable:rule[1]};
}
