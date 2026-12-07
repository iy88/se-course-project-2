import { expect, test } from "@playwright/test";
import { mockAccountApi } from "./account-api.mjs";

export function accountTransportSmoke(heading, role) {
  test("serves the SPA and exercises the same-origin account test double", async ({ page }) => {
    const identity = await mockAccountApi(page, role);
    await page.goto("/");
    await expect(page.getByRole("heading", { name: heading })).toBeVisible();

    const result = await page.evaluate(
      async ({ email }) => {
        const path = "/api/v1/account/session";
        const anonymous = await fetch(path);
        const entry = await fetch("/api/v1/account/entry-context");
        const { csrfToken } = await entry.json();
        const login = await fetch(path, {
          method: "POST",
          headers: { "Content-Type": "application/json", "X-CSRF-Token": csrfToken },
          body: JSON.stringify({ email, password: "mock-test-only" }),
        });
        const restored = await fetch(path);
        const signOut = await fetch(path, { method: "DELETE" });
        const signedOut = await fetch(path);
        return {
          statuses: [
            anonymous.status,
            entry.status,
            login.status,
            restored.status,
            signOut.status,
            signedOut.status,
          ],
          identity: await restored.json(),
        };
      },
      { email: identity.email },
    );

    expect(result.statuses).toEqual([401, 200, 200, 200, 204, 401]);
    expect(result.identity).toEqual(identity);
  });
}
