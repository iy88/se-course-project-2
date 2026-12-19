export function QaBanners({
  notice,
  actionError,
  onDismissNotice,
  onDismissError,
}: {
  notice: string | null;
  actionError: string | null;
  onDismissNotice: () => void;
  onDismissError: () => void;
}) {
  return (
    <>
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
