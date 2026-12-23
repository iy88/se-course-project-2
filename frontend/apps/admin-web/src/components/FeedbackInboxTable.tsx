import { feedbackTransferReason } from "@project2/ui/feedback-labels";
import type { FeedbackInboxItem, FeedbackInboxPage } from "../api";
import { feedbackStageLabel, feedbackTypeLabel, formatDateTime } from "../labels";
import { Pagination } from "./Pagination";

function stageCell(item: FeedbackInboxItem) {
  const stage = feedbackStageLabel(item.stage);
  return item.pendingTransferRequest ? `${stage}（待转派）` : stage;
}

export function FeedbackInboxTable({
  page,
  onSelect,
  onPage,
  onSize,
  sizes,
}: {
  page: FeedbackInboxPage;
  onSelect: (item: FeedbackInboxItem) => void;
  onPage: (next: number) => void;
  onSize: (next: number) => void;
  sizes: readonly number[];
}) {
  return (
    <>
      <div
        className="table-scroll"
        role="region"
        aria-labelledby="feedback-inbox-caption"
        tabIndex={0}
      >
        <table className="table">
          <caption id="feedback-inbox-caption" className="visually-hidden">
            反馈处理列表
          </caption>
          <thead>
            <tr>
              <th scope="col">目标</th>
              <th scope="col">类型</th>
              <th scope="col">阶段</th>
              <th scope="col">提交时间</th>
              <th scope="col">更新时间</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            {page.items.map((item) => (
              <tr key={item.feedbackId}>
                <td>{item.targetLabel}</td>
                <td>{feedbackTypeLabel(item.type)}</td>
                <td>
                  {stageCell(item)}
                  {!item.pendingTransferRequest && item.transferReason && (
                    <div className="muted feedback-transfer-reason">
                      {feedbackTransferReason(item.transferReason, item.hasAssignee)}
                    </div>
                  )}
                </td>
                <td>{formatDateTime(item.submittedAt)}</td>
                <td>{formatDateTime(item.updatedAt)}</td>
                <td>
                  <button type="button" className="link-button" onClick={() => onSelect(item)}>
                    查看
                  </button>
                </td>
              </tr>
            ))}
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
    </>
  );
}
