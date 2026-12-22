import { createApiClient } from "@project2/api-client";
import { materialMethods } from "@project2/api-client/material";
import { maintenanceMethods } from "@project2/api-client/maintenance";
import { qaMethods } from "@project2/api-client/qa";

// The shared client reports an expired session through this hook. The shell installs it once so
// any business request that returns 401 drops the local identity in one place.
let unauthorizedHandler: (() => void) | undefined;

const client = createApiClient(() => {
  unauthorizedHandler?.();
});

export const api = {
  ...client,
  materials: materialMethods(client.request),
  maintenance: maintenanceMethods(client.request),
  qa: qaMethods(client.request),
};

export function setUnauthorizedHandler(handler: (() => void) | undefined) {
  unauthorizedHandler = handler;
}
