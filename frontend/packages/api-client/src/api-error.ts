import { AxiosHeaders, type AxiosError } from "axios";
import type { components } from "@project2/contracts";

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

function parseRetryAfter(value: unknown): number | undefined {
  if (typeof value !== "string" && typeof value !== "number") return undefined;
  const digits = String(value).trim();
  if (!/^[0-9]+$/u.test(digits)) return undefined;
  const seconds = Number(digits);
  return Number.isSafeInteger(seconds) && seconds > 0 ? seconds : undefined;
}

export function apiError(error: AxiosError<unknown>) {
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
