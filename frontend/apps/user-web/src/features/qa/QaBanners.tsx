export function QaBanners({
  notice,
  actionError,
  reconnectAvailable,
  onReconnect,
  onDismissNotice,
  onDismissError,
}: {
  notice: string | null;
  actionError: string | null;
  reconnectAvailable: boolean;
  onReconnect: () => void;
  onDismissNotice: () => void;
  onDismissError: () => void;
}) {
  return (
    <>
      {reconnectAvailable ? (
        <div className="qa-banner qa-banner-info" role="status">
          <span>连接已关闭，当前内容已重新核验。</span>
          <button type="button" className="button button-secondary button-sm" onClick={onReconnect}>
            重新连接
          </button>
        </div>
      ) : null}
      {notice ? (
        <div className="qa-banner qa-banner-info" role="status">
          <span>{notice}</span>
          <button type="button" className="link-button" onClick={onDismissNotice}>
            知道了
          </button>
        </div>
      ) : null}
      {actionError ? (
        <div className="qa-banner qa-banner-error" role="alert">
          <span>{actionError}</span>
          <button type="button" className="link-button" onClick={onDismissError}>
            关闭
          </button>
        </div>
      ) : null}
    </>
  );
}
