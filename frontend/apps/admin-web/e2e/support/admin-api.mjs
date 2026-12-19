import { createAdminServer } from "./admin-server.mjs";

const API_PREFIX = "/api/v1";

function parseBody(request) {
  const raw = request.postData();
  if (!raw) {
    return undefined;
  }
  try {
    return JSON.parse(raw);
  } catch {
    return undefined;
  }
}

/**
 * Installs the same-origin double. Passing a browser context shares one server between its pages,
 * which is what a real tab pair shares; passing a page keeps the state private to that page.
 */
export async function mockAdminApi(target, { invitations } = {}) {
  const server = createAdminServer();
  await target.route("**/api/v1/**", async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const input = {
      method: request.method(),
      path: url.pathname.startsWith(API_PREFIX)
        ? url.pathname.slice(API_PREFIX.length)
        : url.pathname,
      query: Object.fromEntries(url.searchParams),
      headers: request.headers(),
      body: parseBody(request),
    };
    const result = invitations?.handle(input, server.state) ?? server.handle(input);
    const response = { status: result.status, headers: result.headers ?? {} };
    if (result.json !== undefined) {
      response.json = result.json;
    } else if (result.body !== undefined) {
      response.body = result.body;
    }
    await route.fulfill(response);
  });
  return server;
}
