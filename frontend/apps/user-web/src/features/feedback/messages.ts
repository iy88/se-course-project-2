import { ApiError } from "@project2/api-client";

/** Sender/detail read and dispute copy for the feedback contract. */
export function userFeedbackErrorMessage(
  error: unknown,
  fallback = "操作未完成，请稍后重试。",
): string {
  if (!(error instanceof ApiError)) return fallback;
  switch (error.status) {
    case 401:
      return "需要重新登录。";
    case 403:
      return "当前账号没有此操作权限。";
    case 404:
      return "该事项已失效或你暂无访问权限";
    case 409:
      return "当前反馈状态已更新，请刷新后重试。";
    case 422:
      return "填写内容不符合要求，请检查后重试。";
    case 503:
      return "反馈服务暂不可用，请稍后重试。";
    default:
      return error.message || fallback;
  }
}
