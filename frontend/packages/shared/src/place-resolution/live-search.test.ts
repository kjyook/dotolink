import { describe, expect, it } from "vitest";
import { createLivePlaceSearch, reduceLivePlaceSearch, sourceAddressRegion, composeLiveSearchQuery } from "./live-search";

describe("live search dispatch policy", () => {
  it("waits 350ms, coalesces edits, and permits only explicit one-code-point search", () => {
    let t = reduceLivePlaceSearch(createLivePlaceSearch(), { type: "EDIT", query: "느", now: 0 });
    expect(t.state.dueAt).toBeNull();
    t = reduceLivePlaceSearch(t.state, { type: "EDIT", query: "느린", now: 10 });
    expect(reduceLivePlaceSearch(t.state, { type: "TICK", now: 359 }).dispatch).toBeNull();
    t = reduceLivePlaceSearch(t.state, { type: "EDIT", query: "느린꿈", now: 100 });
    t = reduceLivePlaceSearch(t.state, { type: "TICK", now: 450 });
    expect(t.dispatch?.query).toBe("느린꿈");
    expect(reduceLivePlaceSearch(t.state, { type: "SUBMIT", query: "느린꿈", now: 451 }).dispatch).toBeNull();
    expect(reduceLivePlaceSearch(createLivePlaceSearch(), { type: "SUBMIT", query: "느", now: 0 }).dispatch?.query).toBe("느");
  });
  it("counts the typed name independently of a prefixed region, including IME completion", () => {
    let t = reduceLivePlaceSearch(createLivePlaceSearch(), { type: "EDIT", query: "대구 남구 느", input: "느", now: 0 });
    expect(reduceLivePlaceSearch(t.state, { type: "TICK", now: 400 }).dispatch).toBeNull();
    t = reduceLivePlaceSearch(t.state, { type: "COMPOSITION", active: true, now: 500 });
    t = reduceLivePlaceSearch(t.state, { type: "COMPOSITION", active: false, now: 600 });
    expect(reduceLivePlaceSearch(t.state, { type: "TICK", now: 950 }).dispatch).toBeNull();
    t = reduceLivePlaceSearch(t.state, { type: "EDIT", query: "대구 남구 느린", input: "느린", now: 1000 });
    expect(reduceLivePlaceSearch(t.state, { type: "TICK", now: 1350 }).dispatch?.query).toBe("대구 남구 느린");
  });
  it("keeps one outstanding call and dispatches only the latest queued query", () => {
    let t = reduceLivePlaceSearch(createLivePlaceSearch(), { type: "OPEN", query: "대구 느린꿈", now: 0 });
    const first = t.dispatch!.revision;
    t = reduceLivePlaceSearch(t.state, { type: "EDIT", query: "대구 카페", now: 10 });
    t = reduceLivePlaceSearch(t.state, { type: "EDIT", query: "대구 남구 느린꿈", now: 20 });
    t = reduceLivePlaceSearch(t.state, { type: "TICK", now: 400 });
    expect(t.dispatch).toBeNull();
    t = reduceLivePlaceSearch(t.state, { type: "SETTLED", revision: first, now: 500 });
    expect(t.dispatch?.query).toBe("대구 남구 느린꿈");
    expect(reduceLivePlaceSearch(t.state, { type: "SETTLED", revision: first, now: 600 }).state).toBe(t.state);
  });
  it("suppresses IME input until composition ends", () => {
    let t = reduceLivePlaceSearch(createLivePlaceSearch(), { type: "COMPOSITION", active: true, now: 0 });
    t = reduceLivePlaceSearch(t.state, { type: "EDIT", query: "이얼즈", now: 1 });
    expect(reduceLivePlaceSearch(t.state, { type: "TICK", now: 500 }).dispatch).toBeNull();
    t = reduceLivePlaceSearch(t.state, { type: "COMPOSITION", active: false, now: 600 });
    expect(reduceLivePlaceSearch(t.state, { type: "TICK", now: 949 }).dispatch).toBeNull();
    expect(reduceLivePlaceSearch(t.state, { type: "TICK", now: 950 }).dispatch?.query).toBe("이얼즈");
  });
  it("never retries a 429 by timer; the user must act after cooldown", () => {
    let t = reduceLivePlaceSearch(createLivePlaceSearch(), { type: "OPEN", query: "느린꿈", now: 0 });
    t = reduceLivePlaceSearch(t.state, { type: "SETTLED", revision: t.dispatch!.revision, now: 10, retryAfterSeconds: 2 });
    t = reduceLivePlaceSearch(t.state, { type: "EDIT", query: "대구 느린꿈", now: 100 });
    expect(reduceLivePlaceSearch(t.state, { type: "TICK", now: 3000 }).dispatch).toBeNull();
    expect(reduceLivePlaceSearch(t.state, { type: "SUBMIT", query: "대구 느린꿈", now: 3000 }).dispatch?.query).toBe("대구 느린꿈");
  });
  it("shows only source-grounded regions and does not prefix an explicit address", () => {
    expect(sourceAddressRegion("대구 남구 이천로19길 62-2 1층")).toBe("대구 남구");
    expect(sourceAddressRegion("교동 감성 술집")).toBeNull();
    expect(composeLiveSearchQuery("느린꿈", "대구 남구")).toBe("대구 남구 느린꿈");
    expect(composeLiveSearchQuery("대구 느린꿈", "대구 남구")).toBe("대구 느린꿈");
    expect(composeLiveSearchQuery("이천로19길 62-2", "대구 남구")).toBe("이천로19길 62-2");
  });
});
