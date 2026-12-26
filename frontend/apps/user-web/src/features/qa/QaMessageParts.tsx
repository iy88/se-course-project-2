import type { ReactNode } from "react";
import { qaCitationProjection } from "@project2/api-client";
import type { QaMarkdownCitation } from "@project2/ui/qa-markdown";
import { citationDisplayTitle } from "./citation-labels";
import { ChevronRightIcon } from "./icons";
import { QaMarkdown } from "./markdown";
import { useQaMessageView, type QaMessageViewValue } from "./QaMessageContext";
import type { QaAssistantMessage, QaCitationView, QaSessionSnapshot } from "./types";

type BasisEntry = { versionId: string; title: string };

function answerCitations(view: QaMessageViewValue, answerVersionId: string): QaCitationView[] {
  return view.citations
    .filter((citation) => citation.answerVersionId === answerVersionId)
    .slice()
    .sort((left, right) => left.ordinal - right.ordinal);
}

function versionEntries(citations: readonly QaCitationView[]): BasisEntry[] {
  const entries: BasisEntry[] = [];
  const seen = new Set<string>();
  for (const citation of citations) {
    if (seen.has(citation.materialVersionId)) continue;
    seen.add(citation.materialVersionId);
    entries.push({
      versionId: citation.materialVersionId,
      title: citationDisplayTitle(citation),
    });
  }
  return entries;
}

export type BasisChange = {
  added: BasisEntry[];
  removed: BasisEntry[];
  replaced: boolean;
};

export function computeBasisChange(
  snapshot: QaSessionSnapshot | null,
  answerVersionId: string,
): BasisChange | null {
  if (!snapshot) return null;
  const index = snapshot.messages.findIndex(
    (message) => message.role === "ASSISTANT" && message.messageId === answerVersionId,
  );
  if (index < 0) return null;
  const current = versionEntries(
    snapshot.sourceSummaries.filter((citation) => citation.answerVersionId === answerVersionId),
  );
  let previous: BasisEntry[] | null = null;
  for (let cursor = index - 1; cursor >= 0; cursor -= 1) {
    const message = snapshot.messages[cursor];
    if (message?.role === "ASSISTANT" && message.status === "COMPLETED") {
      previous = versionEntries(
        snapshot.sourceSummaries.filter(
          (citation) => citation.answerVersionId === message.messageId,
        ),
      );
      break;
    }
  }
  if (!previous && snapshot.messages[0]?.parentMessageId) return null;
  const previousIds = new Set((previous ?? []).map((entry) => entry.versionId));
  const currentIds = new Set(current.map((entry) => entry.versionId));
  const added = current.filter((entry) => !previousIds.has(entry.versionId));
  const removed = (previous ?? []).filter((entry) => !currentIds.has(entry.versionId));
  if (added.length === 0 && removed.length === 0) return null;
  return { added, removed, replaced: added.length > 0 && removed.length > 0 };
}

function citationMarker(line: string): boolean {
  return /^[ \t]*\[cite:([1-9][0-9]*(?:,[1-9][0-9]*)*)\][ \t]*$/u.test(line);
}

function validCitationMarker(line: string, validOrdinals: ReadonlySet<number>): boolean {
  const match = /^[ \t]*\[cite:([1-9][0-9]*(?:,[1-9][0-9]*)*)\][ \t]*$/u.exec(line);
  if (!match) return false;
  return (match[1] ?? "").split(",").some((raw) => validOrdinals.has(Number(raw)));
}

function contentHasBody(content: string): boolean {
  const withoutMarkers = content
    .split(/\r\n|\n|\r/u)
    .filter((line) => !citationMarker(line))
    .join("\n");
  return withoutMarkers.trim() !== "";
}

type UncitedScan = { fence: string | null; blockSeen: boolean; blockSupported: boolean };

function flushUnsupportedBlock(state: UncitedScan): boolean {
  if (state.blockSeen && !state.blockSupported) return true;
  state.blockSeen = false;
  state.blockSupported = false;
  return false;
}

function updateFence(state: UncitedScan, marker: string): boolean {
  if (state.fence === null) {
    if (flushUnsupportedBlock(state)) return true;
    state.fence = marker;
    state.blockSeen = true;
    return false;
  }
  if (state.fence !== marker) return false;
  state.fence = null;
  return flushUnsupportedBlock(state);
}

function applyCitationMarker(
  state: UncitedScan,
  line: string,
  validOrdinals: ReadonlySet<number>,
): void {
  if (validCitationMarker(line, validOrdinals)) {
    if (state.blockSeen) state.blockSupported = true;
    return;
  }
  state.blockSeen = true;
  state.blockSupported = false;
}

function scanUncitedLine(
  state: UncitedScan,
  line: string,
  validOrdinals: ReadonlySet<number>,
): boolean {
  const trimmed = line.trim();
  const fenceMatch = /^ {0,3}(`{3,}|~{3,})/u.exec(line);
  if (fenceMatch) {
    const marker = fenceMatch[1]?.[0] ?? "`";
    return updateFence(state, marker);
  }
  if (state.fence !== null) return false;
  if (trimmed === "") return flushUnsupportedBlock(state);
  if (citationMarker(line)) {
    applyCitationMarker(state, line, validOrdinals);
    return false;
  }
  if (!trimmed.startsWith("#")) state.blockSeen = true;
  return false;
}

function hasUncitedContent(content: string, validOrdinals: ReadonlySet<number>): boolean {
  const state: UncitedScan = { fence: null, blockSeen: false, blockSupported: false };
  for (const line of content.split(/\r\n|\n|\r/u)) {
    if (scanUncitedLine(state, line, validOrdinals)) return true;
  }
  return flushUnsupportedBlock(state);
}

function answerScope(content: string, valid: readonly number[], files: number, course?: boolean) {
  if (valid.length === 0) {
    if (course) return files ? "both" : "course";
    if (files) return "uncited";
    return course === false ? "general" : "unknown";
  }
  return hasUncitedContent(content, new Set(valid)) ? "mixed" : "material";
}

const scopeNotes = {
  general: "通用知识补充，无课程资料支持。",
  course: "本轮参考了课程正文或目录信息。",
  both: "本轮参考了课程内容和资料，未标注具体引用。",
  uncited: "本轮提供了相关资料，回答未标注具体引用。",
  unknown: "此回答未标注资料引用。",
  mixed: "标注引用处可查阅资料原文，其余内容可能来自课程正文或通用知识。",
};

function BasisChangeNotice({ change }: { change: BasisChange }) {
  const format = (entries: readonly BasisEntry[]) => entries.map((entry) => entry.title).join("、");
  return (
    <div
      className="qa-basis-change"
      role="status"
      data-basis-change={change.replaced ? "replaced" : "changed"}
    >
      {change.added.length > 0 ? (
        <span className="qa-basis-added">新增依据：{format(change.added)}</span>
      ) : null}
      {change.removed.length > 0 ? (
        <span className="qa-basis-removed">移除依据：{format(change.removed)}</span>
      ) : null}
      {change.replaced ? (
        <span className="qa-basis-replaced">
          替换依据：{format(change.removed)} → {format(change.added)}
        </span>
      ) : null}
    </div>
  );
}

export function QaThinkingPanel({ message }: { message: QaAssistantMessage }) {
  const view = useQaMessageView();
  if (!view) return null;
  const thinking = message.thinking;
  if (thinking === null || thinking.trim() === "") return null;
  const hasContent = message.content !== "";
  const manual = Object.prototype.hasOwnProperty.call(view.thinkingOpen, message.messageId)
    ? view.thinkingOpen[message.messageId]
    : undefined;
  const expanded = manual !== undefined ? manual : !hasContent;
  return (
    <section
      className="qa-thinking"
      aria-label="模型思考"
      data-thinking-state={expanded ? "expanded" : "collapsed"}
    >
      <div className="qa-thinking-head">
        {hasContent ? (
          <button
            type="button"
            className="qa-thinking-toggle"
            aria-expanded={expanded}
            aria-label={expanded ? "收起模型思考" : "展开模型思考"}
            title={expanded ? "收起模型思考" : "展开模型思考"}
            onClick={() => view.onThinkingToggle?.(message.messageId, !expanded)}
          >
            <ChevronRightIcon />
            <span>模型思考</span>
          </button>
        ) : (
          <div className="qa-thinking-title">
            <span>模型思考</span>
            <span className="qa-thinking-live">思考中…</span>
          </div>
        )}
      </div>
      {expanded ? (
        <div className="qa-thinking-body">
          <QaMarkdown markdown={thinking} variant="thinking" citations={[]} />
        </div>
      ) : null}
    </section>
  );
}

export function QaAnswerBody({ message }: { message: QaAssistantMessage }) {
  const view = useQaMessageView();
  if (!view) return null;
  const citations = answerCitations(view, message.messageId);
  const change = computeBasisChange(view.snapshot, message.messageId);
  const projection = qaCitationProjection(message.content, citations);
  const markdown = projection.lines.join("\n");
  const hasBody = contentHasBody(markdown);
  const scope = hasBody
    ? answerScope(markdown, projection.ordinals, citations.length, message.hasCourseEvidence)
    : "material";
  const CitationMark = view.CitationMark;
  const renderCitation = (citation: QaMarkdownCitation, label: string): ReactNode => (
    <CitationMark
      citationId={citation.citationId}
      label={label}
      onSelect={(selected) => view.onCitationSelect?.(selected, message.messageId)}
    />
  );
  return (
    <div className="qa-answer-body" data-answer-scope={scope}>
      {change ? <BasisChangeNotice change={change} /> : null}
      {hasBody && scope !== "material" ? (
        <p
          className={`qa-scope-notice ${scope === "general" ? "is-general" : "is-mixed"}`}
          data-scope={scope}
          role="note"
        >
          {scopeNotes[scope]}
        </p>
      ) : null}
      {message.content !== "" ? (
        <QaMarkdown
          markdown={message.content}
          citations={citations}
          renderCitation={renderCitation}
          variant="answer"
        />
      ) : null}
    </div>
  );
}
