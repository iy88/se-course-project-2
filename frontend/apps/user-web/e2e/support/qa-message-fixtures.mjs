import { QA_IDS, unknownUsage } from "./fake-qa-api.mjs";

export const userMessage = (overrides = {}) => ({
  messageId: QA_IDS.question,
  parentMessageId: null,
  role: "USER",
  text: "解释低通滤波",
  attachments: [],
  createdAt: new Date().toISOString(),
  ...overrides,
});

export const assistantMessage = (overrides = {}) => ({
  messageId: QA_IDS.answer,
  parentMessageId: QA_IDS.question,
  role: "ASSISTANT",
  status: "COMPLETED",
  thinking: null,
  content: "",
  queryTokenUsage: unknownUsage(),
  createdAt: new Date().toISOString(),
  endedAt: new Date().toISOString(),
  ...overrides,
});
