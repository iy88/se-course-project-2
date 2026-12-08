import { createApiClient } from "@project2/api-client";

// The shared client reports an expired session through this hook. The shell installs it once so
// any business request that returns 401 drops the local identity in one place.
let unauthorizedHandler: (() => void) | undefined;

export const api = createApiClient(() => {
  unauthorizedHandler?.();
});

export function setUnauthorizedHandler(handler: (() => void) | undefined) {
  unauthorizedHandler = handler;
}
