import { createApiClient } from "@project2/api-client";
import { materialMethods } from "@project2/api-client/material";

// The shared client reports an expired session through this hook. The shell installs it once so
// any business request that returns 401 drops the local identity in one place.
let unauthorizedHandler: (() => void) | undefined;

const client = createApiClient(() => {
  unauthorizedHandler?.();
});

// The material module is a separate entry point of the shared package, so it is composed onto the
// client here instead of being imported by the client's own entry point.
export const api = { ...client, materials: materialMethods(client.request) };

export function setUnauthorizedHandler(handler: (() => void) | undefined) {
  unauthorizedHandler = handler;
}
