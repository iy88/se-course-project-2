import { createApiClient } from "@project2/api-client";
import { maintenanceMethods } from "@project2/api-client/maintenance";

// The shared client reports an expired session through this hook. The shell installs it once so
// any business request that returns 401 drops the local identity in one place.
let unauthorizedHandler: (() => void) | undefined;

const client = createApiClient(() => {
  unauthorizedHandler?.();
});

export const api = {
  ...client,
  maintenance: maintenanceMethods(client.request),
};

export function setUnauthorizedHandler(handler: (() => void) | undefined) {
  unauthorizedHandler = handler;
}
