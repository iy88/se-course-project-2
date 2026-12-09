import type { createApiClient, components } from "@project2/api-client";

export type AccountApi = ReturnType<typeof createApiClient>["account"];
export type Identity = components["schemas"]["IdentityView"];
