import type { CourseTaxonomyEntry } from "./api";
import { courseErrorMessage } from "./messages";
import type { TaxonomySelections } from "./taxonomyEditorState";

const statusLabels: Record<CourseTaxonomyEntry["status"], string> = {
  ACTIVE: "已启用",
  PROPOSED: "待审核",
  DISABLED: "已停用",
};

function statusSuffix(entry: CourseTaxonomyEntry): string {
  return entry.status === "ACTIVE" ? "" : `（${statusLabels[entry.status]}）`;
}

export function TaxonomyLoading() {
  return (
    <div className="status-card loading-card" role="status">
      <span className="spinner" aria-hidden="true" />
      <p>正在加载分类与标签…</p>
    </div>
  );
}

export function TaxonomyLoadError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <div className="notice notice-error" role="alert">
      {courseErrorMessage(error, "分类与标签加载失败，请重试。")}
      <button type="button" className="link-button" onClick={onRetry}>
        重试
      </button>
    </div>
  );
}

function TaxonomyCategoryFields({
  selections,
  categoryChoices,
  busy,
}: {
  selections: TaxonomySelections;
  categoryChoices: CourseTaxonomyEntry[];
  busy: boolean;
}) {
  return (
    <>
      <label className="field">
        <span>课程分类</span>
        <select
          value={selections.selectedCategoryId}
          onChange={(event) => selections.setSelectedCategoryId(event.target.value)}
          disabled={busy}
        >
          <option value="">不设置分类</option>
          {categoryChoices.map((entry) => (
            <option key={entry.id} value={entry.id}>
              {entry.name}
              {statusSuffix(entry)}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>新建分类提案</span>
        <input
          value={selections.newCategoryName}
          onChange={(event) => selections.setNewCategoryName(event.target.value)}
          disabled={busy}
          placeholder="填写后将新建分类并绑定本课"
        />
      </label>
    </>
  );
}

function TaxonomyTagFields({
  selections,
  tagChoices,
  busy,
}: {
  selections: TaxonomySelections;
  tagChoices: CourseTaxonomyEntry[];
  busy: boolean;
}) {
  return (
    <>
      <fieldset className="check-list">
        <legend>标签</legend>
        {tagChoices.length === 0 ? <p className="muted">暂无现有标签。</p> : null}
        {tagChoices.map((entry) => (
          <label key={entry.id} className="check-row">
            <input
              type="checkbox"
              checked={selections.selectedTagIds.includes(entry.id)}
              onChange={() => selections.toggleTag(entry.id)}
              disabled={busy}
            />
            <span>
              {entry.name}
              {statusSuffix(entry)}
            </span>
          </label>
        ))}
      </fieldset>

      <div className="inline-form">
        <label className="field field-grow">
          <span>新建标签提案</span>
          <input
            value={selections.tagDraftName}
            onChange={(event) => selections.setTagDraftName(event.target.value)}
            disabled={busy}
            placeholder="输入标签名称"
          />
        </label>
        <button
          type="button"
          className="button button-secondary"
          onClick={selections.addNewTag}
          disabled={busy || selections.tagDraftName.trim() === ""}
        >
          添加新标签
        </button>
      </div>
      {selections.newTags.length > 0 ? (
        <ul className="reference-list">
          {selections.newTags.map((tag) => (
            <li key={tag.clientRef} className="reference-row">
              <span>新标签：{tag.name}（保存后绑定本课）</span>
              <button
                type="button"
                className="button button-secondary button-sm"
                onClick={() => selections.removeNewTag(tag.clientRef)}
                disabled={busy}
              >
                移除
              </button>
            </li>
          ))}
        </ul>
      ) : null}
    </>
  );
}

function TaxonomyRenameFields({
  selections,
  activeTags,
  selectedCategory,
  busy,
}: {
  selections: TaxonomySelections;
  activeTags: CourseTaxonomyEntry[];
  selectedCategory: CourseTaxonomyEntry | undefined;
  busy: boolean;
}) {
  return (
    <>
      {selectedCategory && selectedCategory.status === "ACTIVE" ? (
        <label className="field">
          <span>分类「{selectedCategory.name}」改名提案</span>
          <input
            value={selections.renameCategoryName}
            onChange={(event) => selections.setRenameCategoryName(event.target.value)}
            disabled={busy}
            placeholder="留空表示不改名"
          />
        </label>
      ) : null}
      {activeTags.map((entry) => (
        <label key={entry.id} className="field">
          <span>标签「{entry.name}」改名提案</span>
          <input
            value={selections.renameTags[entry.id] ?? ""}
            onChange={(event) => selections.updateRenameTag(entry.id, event.target.value)}
            disabled={busy}
            placeholder="留空表示不改名"
          />
        </label>
      ))}
    </>
  );
}

export function TaxonomyForm({
  selections,
  categoryChoices,
  tagChoices,
  activeTags,
  selectedCategory,
  busy,
}: {
  selections: TaxonomySelections;
  categoryChoices: CourseTaxonomyEntry[];
  tagChoices: CourseTaxonomyEntry[];
  activeTags: CourseTaxonomyEntry[];
  selectedCategory: CourseTaxonomyEntry | undefined;
  busy: boolean;
}) {
  return (
    <div className="form">
      <TaxonomyCategoryFields
        selections={selections}
        categoryChoices={categoryChoices}
        busy={busy}
      />
      <TaxonomyTagFields selections={selections} tagChoices={tagChoices} busy={busy} />
      <TaxonomyRenameFields
        selections={selections}
        activeTags={activeTags}
        selectedCategory={selectedCategory}
        busy={busy}
      />
    </div>
  );
}

export function TaxonomyFooter({
  error,
  conflict,
  status,
  busy,
  onReloadLatest,
  onSave,
}: {
  error: string;
  conflict: boolean;
  status: string;
  busy: boolean;
  onReloadLatest: () => void;
  onSave: () => void;
}) {
  return (
    <>
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      {conflict ? (
        <div className="notice notice-error" role="alert">
          <span>草稿已被其他编辑更新，你的未保存分类仍保留，请核对后再次保存。</span>
          <button type="button" className="link-button" onClick={onReloadLatest}>
            加载最新内容
          </button>
        </div>
      ) : null}
      {status ? (
        <p className="notice" role="status">
          {status}
        </p>
      ) : null}
      <div className="actions">
        <button type="button" className="button" disabled={busy} onClick={onSave}>
          {busy ? "正在保存…" : "保存分类与标签"}
        </button>
      </div>
    </>
  );
}
