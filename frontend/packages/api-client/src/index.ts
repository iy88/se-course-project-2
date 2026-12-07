import axios, { AxiosHeaders, type AxiosError } from "axios";
import type { components } from "@project2/contracts";

export type { components, paths } from "@project2/contracts";
type ErrorBody = components["schemas"]["ApiError"];

export class ApiError extends Error {
  readonly code: string;
  readonly status?: number;
  readonly details?: ErrorBody["details"];
  readonly traceId?: string;
  readonly retryAfterSeconds?: number;

  constructor(
    code: string,
    message: string,
    status?: number,
    details?: ErrorBody["details"],
    traceId?: string,
    retryAfterSeconds?: number,
  ) {
    super(message);
    this.name = "ApiError";
    this.code = code;
    this.status = status;
    this.details = details;
    this.traceId = traceId;
    this.retryAfterSeconds = retryAfterSeconds;
  }
}

type Options = {
  method?: "GET" | "HEAD" | "OPTIONS" | "POST" | "PUT" | "PATCH" | "DELETE";
  query?: object;
  body?: unknown;
  csrf?: { entryToken: string } | "origin-only";
  signal?: AbortSignal;
  handleUnauthorized?: boolean;
};

const prefix = "/api/v1";
const csrfHeader = "X-CSRF-Token";

function validatePath(path: string) {
  const target = new URL(prefix + path, "https://project2.invalid");
  if (
    !path.startsWith("/") ||
    path.startsWith("//") ||
    target.origin !== "https://project2.invalid" ||
    !target.pathname.startsWith(prefix + "/") ||
    /[\\\s?#]/u.test(path)
  ) {
    throw new TypeError("Expected an API-relative path.");
  }
}

function parseRetryAfter(value: unknown): number | undefined {
  if (typeof value !== "string" && typeof value !== "number") return undefined;
  const digits = String(value).trim();
  if (!/^[0-9]+$/u.test(digits)) return undefined;
  const seconds = Number(digits);
  return Number.isSafeInteger(seconds) && seconds > 0 ? seconds : undefined;
}

function apiError(error: AxiosError<unknown>) {
  const status = error.response?.status;
  const body = error.response?.data;
  const data = typeof body === "object" && body !== null ? (body as Partial<ErrorBody>) : {};
  const headers = error.response?.headers;
  const header = (name: string): unknown =>
    headers instanceof AxiosHeaders
      ? headers.get(name)
      : Object.entries(headers ?? {}).find(([key]) => key.toLowerCase() === name)?.[1];
  const traceId = header("x-request-id");
  return new ApiError(
    typeof data.code === "string" ? data.code : status ? "HTTP_ERROR" : "NETWORK_ERROR",
    typeof data.message === "string" ? data.message : "请求失败，请重试。",
    status,
    data.details,
    typeof data.traceId === "string"
      ? data.traceId
      : typeof traceId === "string"
        ? traceId
        : undefined,
    status === 429 ? parseRetryAfter(header("retry-after")) : undefined,
  );
}

export function createApiClient(onUnauthorized?: () => void) {
  const http = axios.create({
    baseURL: prefix,
    allowAbsoluteUrls: false,
    withCredentials: true,
    xsrfCookieName: "__Host-p2_csrf",
    xsrfHeaderName: csrfHeader,
    timeout: 10_000,
  });

  async function request<T>(path: string, options: Options = {}): Promise<T> {
    validatePath(path);

    const method = options.method ?? "GET";
    const write = !["GET", "HEAD", "OPTIONS"].includes(method);
    const entry = write && typeof options.csrf === "object" ? options.csrf.entryToken : undefined;
    try {
      const response = await http.request<T>({
        url: path,
        method,
        params: options.query,
        data: options.body,
        signal: options.signal,
        withXSRFToken: write && options.csrf === undefined,
        headers: entry === undefined ? undefined : { [csrfHeader]: entry },
      });
      return response.data;
    } catch (error) {
      if (!axios.isAxiosError<unknown>(error) || axios.isCancel(error)) {
        throw error;
      }
      if (error.response?.status === 401 && options.handleUnauthorized !== false) {
        onUnauthorized?.();
      }
      throw apiError(error);
    }
  }

  return {
    request,
    account: {
      entryContext: () => request<components["schemas"]["EntryContext"]>("/account/entry-context"),
      session: () =>
        request<components["schemas"]["IdentityView"]>("/account/session", {
          handleUnauthorized: false,
        }),
      signIn: (body: components["schemas"]["SignInRequest"], entryToken: string) =>
        request<components["schemas"]["IdentityView"]>("/account/session", {
          method: "POST",
          body,
          csrf: { entryToken },
          handleUnauthorized: false,
        }),
      signOut: () => request<void>("/account/session", { method: "DELETE", csrf: "origin-only" }),
    },
  };
}
