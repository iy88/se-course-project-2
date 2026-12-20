import "./model-call-table.css";
import { modelCallPurposeLabels } from "../model-usage-api";
import type { ModelCallAttempt, ModelCallPage } from "../model-usage-api";
import {
  countText,
  dimensionText,
  formatDateTime,
  latencyText,
  modelCallOperationLabels,
  modelCallOutcomeLabels,
  outputTokenText,
  providerRequestIdText,
  tokenValueText,
} from "../labels";
import { Pagination } from "./Pagination";

function retryText(call: ModelCallAttempt): string {
  return call.retryOfCallId === null ? "否" : `是，重试自 ${call.retryOfCallId}`;
}

/** Expanded internals stay identifiers and stable codes; the contract returns no text or vectors. */
function CallInternals({ call }: { call: ModelCallAttempt }) {
  return (
    <dl className="detail model-call-detail">
      <div className="detail-row">
        <dt>内部调用号</dt>
        <dd>{call.callId}</dd>
      </div>
      <div className="detail-row">
        <dt>供应商</dt>
        <dd>{call.provider}</dd>
      </div>
      <div className="detail-row">
        <dt>操作</dt>
        <dd>{modelCallOperationLabels[call.operation]}</dd>
      </div>
      <div className="detail-row">
        <dt>发送状态</dt>
        <dd>
          {call.sent === true
            ? "已发送"
            : call.sent === false || call.outcome === "PREPARED"
              ? "未出站"
              : "未确认"}
        </dd>
      </div>
      <div className="detail-row">
        <dt>缓存命中输入 Token</dt>
        <dd>{tokenValueText(call.cacheHitInputTokens ?? null)}</dd>
      </div>
      <div className="detail-row">
        <dt>是否重试</dt>
        <dd>{retryText(call)}</dd>
      </div>
      <div className="detail-row">
        <dt>维度</dt>
        <dd>{dimensionText(call.operation, call.dimensions)}</dd>
      </div>
      <div className="detail-row">
        <dt>稳定错误码</dt>
        <dd>{call.errorCode ?? "无"}</dd>
      </div>
    </dl>
  );
}

function tokenCell(call: ModelCallAttempt) {
  return [
    tokenValueText(call.tokensIn),
    outputTokenText(call.operation, call.tokensOut),
    tokenValueText(call.totalTokens),
  ].join(" / ");
}

export function ModelCallTable({
  page,
  expanded,
  onToggle,
  onPage,
  onSize,
  sizes,
}: {
  page: ModelCallPage;
  expanded: ReadonlySet<string>;
  onToggle: (callId: string) => void;
  onPage: (next: number) => void;
  onSize: (next: number) => void;
  sizes: readonly number[];
}) {
  return (
    <>
      <div
        className="table-scroll model-call-scroll"
        role="region"
        aria-labelledby="model-calls-table-caption"
        tabIndex={0}
      >
        <table className="table table-calls">
          <caption id="model-calls-table-caption" className="visually-hidden">
            模型调用明细
          </caption>
          <thead>
            <tr>
              <th scope="col">时间</th>
              <th scope="col">模型 ID</th>
              <th scope="col">用途</th>
              <th scope="col">状态</th>
              <th scope="col">耗时</th>
              <th scope="col">输入条数</th>
              <th scope="col">Token（输入 / 输出 / 总量）</th>
              <th scope="col">供应商请求号</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            {page.items.map((call) => {
              const open = expanded.has(call.callId);
              return (
                <ModelCallRow
                  key={call.callId}
                  call={call}
                  open={open}
                  onToggle={() => onToggle(call.callId)}
                />
              );
            })}
          </tbody>
        </table>
      </div>
      <Pagination
        page={page.page}
        size={page.size}
        total={page.total}
        onPage={onPage}
        sizes={sizes}
        onSize={onSize}
      />
      <p className="panel-hint">明细读取时间 {formatDateTime(page.asOf)}</p>
    </>
  );
}

function ModelCallRow({
  call,
  open,
  onToggle,
}: {
  call: ModelCallAttempt;
  open: boolean;
  onToggle: () => void;
}) {
  return (
    <>
      <tr>
        <td>{formatDateTime(call.startedAt)}</td>
        <td>{call.model}</td>
        <td>{modelCallPurposeLabels[call.purpose]}</td>
        <td>{modelCallOutcomeLabels[call.outcome]}</td>
        <td>{latencyText(call.latencyMs)}</td>
        <td>{countText(call.inputCount)}</td>
        <td>{tokenCell(call)}</td>
        <td>{providerRequestIdText(call.providerRequestId)}</td>
        <td>
          <button type="button" className="link-button" aria-expanded={open} onClick={onToggle}>
            {open ? "收起" : "展开"}
          </button>
        </td>
      </tr>
      {open ? (
        <tr id={`model-call-${call.callId}`}>
          <td colSpan={9}>
            <CallInternals call={call} />
          </td>
        </tr>
      ) : null}
    </>
  );
}
