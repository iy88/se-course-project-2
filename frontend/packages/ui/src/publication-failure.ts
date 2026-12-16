const reasons = new Map([
  ["INDEX_DEPENDENCY_UNAVAILABLE", "生成课程搜索索引所需的服务暂时不可用。"],
  ["INDEX_EXECUTION_FAILED", "课程搜索索引构建失败。"],
  ["INDEX_VERIFICATION_FAILED", "课程搜索索引未通过核验。"],
  ["INDEX_NOT_VERIFIED", "暂时无法确认课程搜索索引的核验结果。"],
  ["EMBEDDING_TIMEOUT", "处理课程内容时，语义分析服务响应超时。"],
  ["EMBEDDING_VECTOR_INVALID", "语义分析服务返回的结果无法用于课程搜索。"],
  ["EMBEDDING_INTERRUPTED", "课程内容的语义分析被中断。"],
  ["EMBEDDING_RESULT_UNKNOWN", "无法确认课程内容的语义分析结果。"],
]);

export function publicationFailureReason(code?: string | null): string {
  return reasons.get(code ?? "") ?? "暂时无法确定具体原因。";
}
