import { createApiClient } from "./index";
import { materialMethods } from "./material";
import { maintenanceMethods } from "./maintenance";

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
};

export function setUnauthorizedHandler(handler: (() => void) | undefined) {
  unauthorizedHandler = handler;
}
