import type { Options } from "./index";
import type { components } from "@project2/contracts";

type Schemas = components["schemas"];

export type CourseMaintenanceItem = Schemas["CourseMaintenanceItem"];
export type CourseMaintenanceAction = Schemas["CourseMaintenanceAction"];
export type CourseMaintenanceEvent = Schemas["CourseMaintenanceEvent"];
export type CourseMaintenancePage = Schemas["CourseMaintenancePage"];
export type CourseMaintenanceHistoryPage = Schemas["CourseMaintenanceHistoryPage"];
export type CourseMaintenanceStatus = "OPEN" | "CLOSED";
export type CourseMaintenanceDisposition = "SHARED_POOL" | "ADMIN_PENDING" | "ASSIGNED";
export type CourseMaintenanceActionType = CourseMaintenanceAction["action"];

export type CourseMaintenanceListQuery = {
  status?: CourseMaintenanceStatus;
  disposition?: CourseMaintenanceDisposition;
  page?: number;
  size?: number;
};

type MaintenanceRequest = <T>(path: string, options?: Options) => Promise<T>;

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;
const base = "/maintenance-items";

export function isMaintenanceUuid(value: string): boolean {
  return uuidPattern.test(value);
}

function resourceId(value: string): string {
  if (!uuidPattern.test(value)) throw new TypeError("Expected a UUID resource identifier.");
  return encodeURIComponent(value);
}

export function maintenanceMethods(request: MaintenanceRequest) {
  return {
    list: (query: CourseMaintenanceListQuery = {}) =>
      request<CourseMaintenancePage>(base, { query }),
    detail: (itemId: string) => request<CourseMaintenanceItem>(`${base}/${resourceId(itemId)}`),
    history: (itemId: string, query: { page?: number; size?: number } = {}) =>
      request<CourseMaintenanceHistoryPage>(`${base}/${resourceId(itemId)}/history`, {
        query,
      }),
    act: (itemId: string, body: CourseMaintenanceAction, idempotencyKey: string) => {
      if (idempotencyKey.trim() === "") {
        throw new TypeError("Expected a non-empty idempotency key.");
      }
      return request<CourseMaintenanceItem>(`${base}/${resourceId(itemId)}/actions`, {
        method: "POST",
        body,
        headers: { "Idempotency-Key": idempotencyKey },
      });
    },
  };
}

function errorFacts(error: unknown): { status?: number; code?: string } {
  if (typeof error !== "object" || error === null) return {};
  const record = error as { status?: unknown; code?: unknown };
  return {
    status: typeof record.status === "number" ? record.status : undefined,
    code: typeof record.code === "string" ? record.code : undefined,
  };
}

const maintenanceCodeMessages = new Map<string, string>([
  ["MAINTENANCE_ITEM_NOT_FOUND", "该事项已失效或你暂无访问权限。"],
  ["REVISION_CONFLICT", "事项已更新，请刷新后重试。"],
  ["MAINTENANCE_REVISION_CONFLICT", "事项已更新，请刷新后重试。"],
  ["ITEM_CLOSED", "该事项已办结，不能继续操作。"],
  ["ITEM_ASSIGNED", "该事项已有负责人，请刷新后重试。"],
  ["TRANSFER_EXISTS", "该事项已有待确认的移交请求。"],
  ["TRANSFER_NOT_PENDING", "该移交邀请已失效，请刷新后重试。"],
  ["ASSIGNEE_NOT_ELIGIBLE", "目标教师不是当前合格维护人。"],
  ["MAINTAINER_INELIGIBLE", "目标教师不是当前合格维护人。"],
  ["TARGET_NOT_MAINTAINER", "目标教师不是该课程的当前维护人。"],
  ["INVALID_ACTION", "填写内容不符合要求，请检查后重试。"],
]);

const maintenanceStatusMessages = new Map<number, string>([
  [400, "填写内容不符合要求，请检查后重试。"],
  [422, "填写内容不符合要求，请检查后重试。"],
  [401, "需要重新登录。"],
  [403, "当前账号没有此操作权限。"],
  [404, "该事项已失效或你暂无访问权限。"],
  [409, "内容已更新，请刷新后重试。"],
  [503, "维护事项服务暂不可用，请稍后重试。"],
]);

function maintenanceStatusMessage(status: number | undefined): string | undefined {
  return status === undefined ? undefined : maintenanceStatusMessages.get(status);
}

export function maintenanceErrorMessage(
  error: unknown,
  fallback = "维护事项操作未完成，请稍后重试。",
): string {
  const { status, code } = errorFacts(error);
  const codeMessage = code === undefined ? undefined : maintenanceCodeMessages.get(code);
  return codeMessage ?? maintenanceStatusMessage(status) ?? fallback;
}

export function isMaintenanceUnavailableError(error: unknown): boolean {
  const { status } = errorFacts(error);
  return status === 403 || status === 404;
}
