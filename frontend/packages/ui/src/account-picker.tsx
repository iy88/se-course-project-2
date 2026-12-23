import { useEffect, useState } from "react";

export type AccountOption = { accountId: string; displayName: string; email: string };
type AccountPage = { items: readonly AccountOption[]; total: number; size: number };
export type AccountSearch = (query: string, page: number) => Promise<AccountPage>;

type Source =
  | { options: readonly AccountOption[]; search?: never; searchAdmins?: never }
  | { options?: never; search: AccountSearch; searchAdmins?: AccountSearch };

type PickerProps = Source & {
  label: string;
  value: string;
  onChange: (accountId: string) => void;
  disabled: boolean;
};

function directoryQueryHint(query: string) {
  if (query && Array.from(query).length < 2) return "请至少输入 2 个字符。";
  if (query.length > 254) return "搜索内容过长，请缩短至 254 个字符以内。";
  return undefined;
}

function useAccountSearch(lookup: AccountSearch | undefined, query: string, page: number) {
  const [attempt, setAttempt] = useState(0);
  const [response, setResponse] = useState<{
    lookup: AccountSearch;
    query: string;
    page: number;
    attempt: number;
    data: AccountPage | null;
  }>();
  useEffect(() => {
    if (!lookup) return;
    let active = true;
    const accept = (data: AccountPage | null) => {
      if (active) setResponse({ lookup, query, page, attempt, data });
    };
    const timer = setTimeout(
      () => {
        void lookup(query, page).then(accept, () => accept(null));
      },
      query ? 250 : 0,
    );
    return () => {
      active = false;
      clearTimeout(timer);
    };
  }, [lookup, query, page, attempt]);

  const result =
    response &&
    response.lookup === lookup &&
    response.query === query &&
    response.page === page &&
    response.attempt === attempt
      ? response.data
      : undefined;
  return { result, retry: () => setAttempt(attempt + 1) };
}

function AccountPagination({
  result,
  page,
  disabled,
  onPage,
}: {
  result: AccountPage;
  page: number;
  disabled: boolean;
  onPage: (page: number) => void;
}) {
  if (result.total <= result.size && page === 1) return null;
  return (
    <div className="actions">
      <button
        type="button"
        className="link-button"
        disabled={disabled || page === 1}
        onClick={() => onPage(page - 1)}
      >
        上一页
      </button>
      <span>
        第 {page} 页，共 {result.total} 个账号
      </span>
      <button
        type="button"
        className="link-button"
        disabled={disabled || page * result.size >= result.total}
        onClick={() => onPage(page + 1)}
      >
        下一页
      </button>
    </div>
  );
}

export function AccountPicker({
  label,
  value,
  onChange,
  disabled,
  options,
  search,
  searchAdmins,
}: PickerProps) {
  const [text, setText] = useState("");
  const [admins, setAdmins] = useState(false);
  const [page, setPage] = useState(1);
  const query = text.trim().toLowerCase();
  const lookup = admins && searchAdmins ? searchAdmins : search;

  const hint = lookup && directoryQueryHint(query);
  const { result, retry } = useAccountSearch(hint ? undefined : lookup, query, page);
  function reset(nextPage = 1) {
    onChange("");
    setPage(nextPage);
  }

  const items = options
    ? options.filter(
        (account) =>
          account.email.toLowerCase().includes(query) ||
          account.displayName.toLowerCase().includes(query),
      )
    : result?.items;
  return (
    <>
      {searchAdmins ? (
        <label className="field">
          <span>账号角色</span>
          <select
            disabled={disabled}
            value={admins ? "ADMIN" : "TEACHER"}
            onChange={(event) => {
              setAdmins(event.target.value === "ADMIN");
              reset();
            }}
          >
            <option value="TEACHER">教师</option>
            <option value="ADMIN">管理员</option>
          </select>
        </label>
      ) : null}
      <label className="field">
        <span>按邮箱或昵称搜索</span>
        <input
          type="search"
          placeholder="输入邮箱或昵称"
          autoComplete="off"
          value={text}
          disabled={disabled}
          onChange={(event) => {
            const next = event.target.value;
            setText(next);
            if (next.trim().toLowerCase() !== query) reset();
          }}
        />
      </label>
      {hint ? (
        <p role="status" className="panel-hint">
          {hint}
        </p>
      ) : items ? (
        <label className="field">
          <span>{label}</span>
          <select
            disabled={disabled || !items.length}
            value={value}
            onChange={(event) => onChange(event.target.value)}
          >
            <option value="">
              {items.length ? "请选择" : query ? "没有匹配的账号" : "暂无可选账号"}
            </option>
            {items.map((account) => (
              <option key={account.accountId} value={account.accountId}>
                {account.displayName}（{account.email}）
              </option>
            ))}
          </select>
        </label>
      ) : result === null ? (
        <div className="notice notice-error" role="alert">
          查询账号失败。
          <button type="button" className="link-button" disabled={disabled} onClick={retry}>
            重试
          </button>
        </div>
      ) : (
        <p className="panel-hint" role="status">
          正在查询账号…
        </p>
      )}
      {result ? (
        <AccountPagination result={result} page={page} disabled={disabled} onPage={reset} />
      ) : null}
    </>
  );
}
