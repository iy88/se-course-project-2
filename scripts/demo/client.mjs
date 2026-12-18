import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import { randomUUID } from "node:crypto";
import { resolve, dirname, basename } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";

const checkpoint = "backend/.project2/field-course.json";
const origin = "http://127.0.0.1:8080";
const health = await fetch(origin + "/actuator/health", { redirect: "error" });
if (!health.ok || (await health.json()).status !== "UP") throw Error("请先启动 Project2 后端");
const spec = await fetch(origin + "/openapi.json", { redirect: "error" });
if (!spec.ok || !(await spec.json()).paths?.["/account/teacher-applications"])
  throw Error("8080 端口并非课笺后端");
function bootstrap(action) {
  const out = execFileSync(
    "java",
    [
      "-jar",
      "backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar",
      "db",
      action,
      "--env-file=backend/.env.dev",
    ],
    { encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] },
  );
  const manifest = out.match(/credential manifest: (.+)/)?.[1];
  if (!manifest) throw Error("未生成演示账号文件");
  console.log("演示凭据保存在", manifest);
  return manifest;
}
const resume = existsSync(checkpoint) && !process.argv.includes("--fresh");
const state = resume
  ? JSON.parse(readFileSync(checkpoint))
  : { manifest: bootstrap("showcase-accounts"), steps: {}, ids: {} };
function save() {
  const temp = checkpoint + "." + randomUUID();
  writeFileSync(temp, JSON.stringify(state), { mode: 0o600, flag: "wx" });
  renameSync(temp, checkpoint);
}
save();
const accounts = credentials(state.manifest);
function credentials(file) {
  if (
    dirname(resolve(file)) !== resolve("backend/.project2") ||
    !/^demo-accounts-\d+\.json$/.test(basename(file))
  )
    throw Error("演示清单路径不匹配");
  return JSON.parse(readFileSync(file)).accounts;
}
export function invitations() {
  if (!state.guest) {
    state.guest = bootstrap("showcase-invitations");
    save();
  }
  accounts.push(...credentials(state.guest));
}
const clients = new Map();
export const ids = state.ids;
export function id(key) {
  return (ids[key] ??= randomUUID());
}
export async function once(key, fn) {
  if (!Object.hasOwn(state.steps, key)) {
    state.steps[key] = (await fn()) ?? true;
    save();
    console.log("✓", key.replace(/[0-9a-f]{8}-[0-9a-f-]{27}/g, ""));
  }
  return state.steps[key];
}
export async function wait(label, fn, tries = 90) {
  for (let i = 0; i < tries; i++) {
    const value = await fn();
    if (value) return value;
    await sleep(2000);
  }
  throw Error(label + " 尚未就绪，请检查后台任务后重跑");
}
export async function login(who) {
  if (clients.has(who)) return clients.get(who);
  const { email, password } = accounts.find((a) => a.email === who + "@example.test");
  const cookies = new Map();
  async function request(path, body, method = body === undefined ? "GET" : "POST", entry) {
    const headers = {
      Origin: origin,
      Cookie: [...cookies].map(([k, v]) => k + "=" + v).join("; "),
    };
    if (method !== "GET") {
      headers["Content-Type"] = "application/json";
      headers["X-CSRF-Token"] =
        entry ?? cookies.get("__Host-p2_csrf") ?? cookies.get("p2_csrf") ?? "";
      headers["Idempotency-Key"] = randomUUID();
    }
    const r = await fetch(origin + "/api/v1" + path, {
      method,
      headers,
      redirect: "manual",
      body: JSON.stringify(body),
    });
    for (const c of r.headers.getSetCookie()) {
      const [key, ...value] = c.split(";")[0].split("=");
      cookies.set(key, value.join("="));
    }
    if (
      r.status === 302 &&
      path.includes("/open?") &&
      r.headers.get("location")?.startsWith("https://")
    )
      return new URL(r.headers.get("location"));
    const data = await r.json().catch(() => null);
    if (!r.ok) throw Error([who, method, path, r.status, data?.code, data?.message].join(" "));
    return data;
  }
  const ctx = await request("/account/entry-context");
  const me = await request("/account/session", { email, password }, "POST", ctx.csrfToken);
  if (ids[who] && ids[who] !== me.accountId) throw Error("账号与进度不一致");
  ids[who] = me.accountId;
  save();
  clients.set(who, request);
  return request;
}
export function renew(who) {
  clients.delete(who);
  return login(who);
}
