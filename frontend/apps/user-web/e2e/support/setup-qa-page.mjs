import { createAccountDouble } from "./fake-account-api.mjs";
import { createDiscoveryDouble } from "./fake-discovery-api.mjs";
import { createQaDouble } from "./fake-qa-api.mjs";

export async function setupQaPage(page, { email = "student@example.test" } = {}) {
  const account = createAccountDouble();
  account.signInAs(email);
  const discovery = createDiscoveryDouble({ empty: true });
  const qa = createQaDouble();
  await account.attach(page);
  await discovery.attach(page);
  await qa.attach(page);
  return { account, discovery, qa };
}

export function contextLimitAlert(page) {
  return page
    .getByRole("alert")
    .filter({ hasText: "本轮输入超出上下文上限，请缩短问题、减少附件或新建对话。" });
}

export function sseFrame(id, event, data) {
  const lines = [];
  if (id !== null) lines.push(`id: ${id}`);
  lines.push(`event: ${event}`);
  lines.push(`data: ${JSON.stringify(data)}`);
  return `${lines.join("\n")}\n\n`;
}
