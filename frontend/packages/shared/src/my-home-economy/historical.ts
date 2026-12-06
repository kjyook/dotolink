import { decodeMyHomeJson, MyHomeContractViolation } from '../my-home-customization';
import * as customizationV1 from '../my-home-customization/historical-v1';
import * as requestsV1 from './historical-v1/requests';
import * as responsesV1 from './historical-v1/responses';
import * as customizationV2 from '../my-home-customization/historical-v2';
import * as requestsV2 from './historical-v2/requests';
import * as responsesV2 from './historical-v2/responses';
import * as customizationV3 from '../my-home-customization/historical-v3';
import * as requestsV3 from './historical-v3/requests';
import * as responsesV3 from './historical-v3/responses';

/** Captured with the original request, in memory only. Never infer a catalog from SAVED. */
export interface MyHomeReceiptContext {
  readonly catalogVersion: string;
  readonly operation: 'CUSTOMIZATION' | 'ATTENDANCE' | 'PURCHASE' | 'QUEST_CLAIM';
  readonly request: unknown;
}
const fail = (): never => {
  throw new MyHomeContractViolation('Historical receipt does not match the frozen request');
};
/** Only terminal information escapes. A historical home/inventory can never become live v4 state. */
export function readHistoricalMyHomeTerminal(value: unknown, context: MyHomeReceiptContext) {
  const readers = context.catalogVersion === 'my-home-v1'
    ? { ...customizationV1, ...requestsV1, ...responsesV1 }
    : context.catalogVersion === 'my-home-v2'
      ? { ...customizationV2, ...requestsV2, ...responsesV2 }
      : context.catalogVersion === 'my-home-v3'
        ? { ...customizationV3, ...requestsV3, ...responsesV3 }
        : fail();
  const { readMyHomeCustomizationRequest, readMyHomeCustomizationResponse,
    readMyHomeAttendanceRequest, readMyHomePurchaseRequest, readMyHomeQuestClaimRequest,
    readMyHomeAttendanceResponse, readMyHomePurchaseResponse, readMyHomeQuestClaimResponse } = readers;
  switch (context.operation) {
    case 'CUSTOMIZATION': {
      const request = readMyHomeCustomizationRequest(context.request);
      const result = readMyHomeCustomizationResponse(value, request.requestId);
      if (
        result.customization.revision !== request.expectedRevision + 1 ||
        JSON.stringify(result.customization.selection) !== JSON.stringify(request.selection)
      )
        return fail();
      return { outcome: result.outcome, amount: 0 };
    }
    case 'PURCHASE': {
      const request = readMyHomePurchaseRequest(context.request);
      if (request.catalogVersion !== context.catalogVersion) return fail();
      const result = readMyHomePurchaseResponse(value, request);
      return { outcome: result.outcome, amount: result.chargedAmount };
    }
    case 'ATTENDANCE': {
      const request = readMyHomeAttendanceRequest(context.request);
      const result = readMyHomeAttendanceResponse(value, request.requestId);
      return { outcome: result.outcome, amount: result.amount, serverTime: result.home.serverTime };
    }
    case 'QUEST_CLAIM': {
      const request = readMyHomeQuestClaimRequest(context.request);
      const result = readMyHomeQuestClaimResponse(value, request);
      return { outcome: result.outcome, amount: result.amount };
    }
    default:
      return fail();
  }
}
export const parseHistoricalMyHomeTerminal = (bytes: Uint8Array, context: MyHomeReceiptContext) =>
  readHistoricalMyHomeTerminal(decodeMyHomeJson(bytes), context);
