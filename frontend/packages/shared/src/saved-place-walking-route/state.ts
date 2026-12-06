import {
  SavedPlaceWalkingRouteContractViolation,
  validateSavedPlaceWalkingRouteCardId,
  validateSavedPlaceWalkingRoutePosition,
  validateSavedPlaceWalkingRouteProblem,
  validateSavedPlaceWalkingRouteResponse,
} from "./contract";
import {
  SAVED_PLACE_WALKING_ROUTE_LOCAL_FAILURE_REASONS,
  type SavedPlaceWalkingRouteEvent,
  type SavedPlaceWalkingRouteFailure,
  type SavedPlaceWalkingRouteRenderRecipe,
  type SavedPlaceWalkingRouteState,
} from "./types";

export const SAVED_PLACE_WALKING_ROUTE_RENDER_RECIPE = Object.freeze({
  sourceCardinality: "ONE_ACTIVE_GEOJSON_SOURCE",
  layerOrder: Object.freeze([
    "BASE_CARTOGRAPHY",
    "ROUTE_CASING",
    "ROUTE_MAIN",
    "SAVED_PLACE_MARKERS_AND_LABELS",
    "CURRENT_LOCATION_SQUIRREL",
  ]) as SavedPlaceWalkingRouteRenderRecipe["layerOrder"],
  initialCamera: "FRAME_ROUTE_AND_ENDPOINTS_ONCE",
  subsequentCamera: "PRESERVE_USER_CAMERA",
  styleRecovery: "REATTACH_ACTIVE_SOURCE_AND_LAYERS",
  straightLineFallback: false,
  automaticReroute: false,
  cameraFollow: false,
}) satisfies SavedPlaceWalkingRouteRenderRecipe;

const nextGeneration = (generation: number): number => {
  if (!Number.isSafeInteger(generation) || generation < 0) {
    throw new SavedPlaceWalkingRouteContractViolation(
      "generation must be a non-negative safe integer",
    );
  }
  if (generation === Number.MAX_SAFE_INTEGER) {
    throw new SavedPlaceWalkingRouteContractViolation(
      "generation exceeded the safe integer range",
    );
  }
  return generation + 1;
};

const frozen = (
  value: Omit<SavedPlaceWalkingRouteState, "squirrelVisible" | "routeVisible">,
): SavedPlaceWalkingRouteState =>
  Object.freeze({
    ...value,
    squirrelVisible: value.phase === "REQUESTING" || value.phase === "READY",
    routeVisible: value.phase === "READY",
  });

export const createInitialSavedPlaceWalkingRouteState = (
  generation = 0,
): SavedPlaceWalkingRouteState => {
  if (!Number.isSafeInteger(generation) || generation < 0) {
    throw new SavedPlaceWalkingRouteContractViolation(
      "generation must be a non-negative safe integer",
    );
  }
  return frozen({
    phase: "IDLE",
    generation,
    cardId: null,
    origin: null,
    response: null,
    failure: null,
    canRetry: false,
  });
};

const purged = (
  phase: SavedPlaceWalkingRouteState["phase"],
  generation: number,
  failure: SavedPlaceWalkingRouteFailure,
  canRetry: boolean,
  retryCardId: string | null = null,
): SavedPlaceWalkingRouteState =>
  frozen({
    phase,
    generation,
    cardId: canRetry ? retryCardId : null,
    origin: null,
    response: null,
    failure: Object.freeze(failure),
    canRetry: canRetry && retryCardId !== null,
  });

const appliesToCurrentGeneration = (
  state: SavedPlaceWalkingRouteState,
  generation: number,
): boolean =>
  Number.isSafeInteger(generation) && generation === state.generation;

/**
 * Pure cross-platform reducer. Side effects are intentionally absent: Web and
 * Native adapters own permission, transport, cancellation and rendering. Every
 * terminal/failure transition removes origin and geometry from route state, and
 * late generations are ignored.
 */
export const reduceSavedPlaceWalkingRouteState = (
  state: SavedPlaceWalkingRouteState,
  event: SavedPlaceWalkingRouteEvent,
): SavedPlaceWalkingRouteState => {
  switch (event.type) {
    case "START": {
      const cardId = validateSavedPlaceWalkingRouteCardId(event.cardId);
      return frozen({
        phase: "ACQUIRING",
        generation: nextGeneration(state.generation),
        cardId,
        origin: null,
        response: null,
        failure: null,
        canRetry: false,
      });
    }
    case "ORIGIN_ACCEPTED": {
      if (
        state.phase !== "ACQUIRING" ||
        state.cardId === null ||
        !appliesToCurrentGeneration(state, event.generation)
      ) {
        return state;
      }
      return frozen({
        phase: "REQUESTING",
        generation: state.generation,
        cardId: state.cardId,
        origin: validateSavedPlaceWalkingRoutePosition(
          event.origin,
          "route origin",
        ),
        response: null,
        failure: null,
        canRetry: false,
      });
    }
    case "REQUEST_SUCCEEDED": {
      if (
        state.phase !== "REQUESTING" ||
        state.cardId === null ||
        state.origin === null ||
        !appliesToCurrentGeneration(state, event.generation)
      ) {
        return state;
      }
      return frozen({
        phase: "READY",
        generation: state.generation,
        cardId: state.cardId,
        origin: state.origin,
        response: validateSavedPlaceWalkingRouteResponse(event.response),
        failure: null,
        canRetry: false,
      });
    }
    case "LOCAL_FAILED": {
      if (
        (state.phase !== "ACQUIRING" && state.phase !== "REQUESTING") ||
        state.cardId === null ||
        !appliesToCurrentGeneration(state, event.generation)
      ) {
        return state;
      }
      if (
        !SAVED_PLACE_WALKING_ROUTE_LOCAL_FAILURE_REASONS.includes(
          event.reason,
        ) ||
        typeof event.retryable !== "boolean"
      ) {
        throw new SavedPlaceWalkingRouteContractViolation(
          "local failure is outside the closed contract",
        );
      }
      return purged(
        "LOCAL_FAILURE",
        state.generation,
        { kind: "LOCAL", reason: event.reason },
        event.retryable,
        state.cardId,
      );
    }
    case "FEATURE_PROBLEM": {
      if (
        state.phase !== "REQUESTING" ||
        state.cardId === null ||
        !appliesToCurrentGeneration(state, event.generation)
      ) {
        return state;
      }
      const problem = validateSavedPlaceWalkingRouteProblem(
        event.problem,
        event.problem.status,
      );
      if (problem.code === "WALKING_ROUTE_NOT_ENABLED") {
        return purged(
          "UNAVAILABLE",
          state.generation,
          { kind: "UNAVAILABLE", code: "WALKING_ROUTE_NOT_ENABLED" },
          false,
        );
      }
      return purged(
        "PROVIDER_FAILURE",
        state.generation,
        { kind: "PROVIDER", code: problem.code },
        problem.retryable,
        state.cardId,
      );
    }
    case "AUTH_HANDOFF": {
      if (
        state.phase === "IDLE" ||
        !appliesToCurrentGeneration(state, event.generation)
      ) {
        return state;
      }
      return purged(
        "AUTH_HANDOFF",
        state.generation,
        { kind: "AUTH_HANDOFF" },
        false,
      );
    }
    case "RENDER_FAILED": {
      if (
        state.phase !== "READY" ||
        !appliesToCurrentGeneration(state, event.generation)
      ) {
        return state;
      }
      return purged(
        "RENDER_FAILURE",
        state.generation,
        { kind: "RENDER" },
        false,
      );
    }
    case "RETRY": {
      if (!state.canRetry || state.cardId === null) return state;
      return frozen({
        phase: "ACQUIRING",
        generation: nextGeneration(state.generation),
        cardId: state.cardId,
        origin: null,
        response: null,
        failure: null,
        canRetry: false,
      });
    }
    case "CLEAR":
      return createInitialSavedPlaceWalkingRouteState(
        nextGeneration(state.generation),
      );
  }
};
