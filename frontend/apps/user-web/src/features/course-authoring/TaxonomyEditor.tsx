import { useEffect } from "react";
import type { CourseTaxonomyEntry } from "./api";
import {
  TaxonomyFooter,
  TaxonomyForm,
  TaxonomyLoadError,
  TaxonomyLoading,
} from "./TaxonomyEditorSections";
import {
  useTaxonomyChoices,
  useTaxonomyPersistence,
  useTaxonomyQueries,
  useTaxonomySelections,
} from "./taxonomyEditorState";

export function TaxonomyEditor({
  courseId,
  revision,
  active = true,
  onSaved,
  onRefresh,
  onDirtyChange,
}: {
  courseId: string;
  revision: number;
  active?: boolean;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
  onDirtyChange?: (dirty: boolean) => void;
}) {
  const { viewQuery, optionsQuery } = useTaxonomyQueries(courseId, active);
  const selections = useTaxonomySelections(viewQuery);
  const { categoryChoices, tagChoices, entryMap } = useTaxonomyChoices(
    optionsQuery.data,
    viewQuery.data,
    selections.viewEntries,
  );
  const persistence = useTaxonomyPersistence({
    courseId,
    revision,
    viewQuery,
    optionsQuery,
    selections,
    entryMap,
    onSaved,
    onRefresh,
  });

  useEffect(() => {
    onDirtyChange?.(selections.dirty);
  }, [selections.dirty, onDirtyChange]);

  useEffect(() => () => onDirtyChange?.(false), [onDirtyChange]);

  if (viewQuery.isPending || optionsQuery.isPending) {
    return <TaxonomyLoading />;
  }

  if (viewQuery.isError || optionsQuery.isError) {
    return (
      <TaxonomyLoadError
        error={viewQuery.error ?? optionsQuery.error}
        onRetry={() => {
          void viewQuery.refetch();
          void optionsQuery.refetch();
        }}
      />
    );
  }

  const activeTags = selections.selectedTagIds
    .map((id) => entryMap.get(id))
    .filter(
      (entry): entry is CourseTaxonomyEntry => entry !== undefined && entry.status === "ACTIVE",
    );
  const selectedCategory = selections.selectedCategoryId
    ? entryMap.get(selections.selectedCategoryId)
    : undefined;

  return (
    <section className="panel" aria-labelledby="draft-taxonomy-heading">
      <h2 id="draft-taxonomy-heading">分类与标签</h2>
      <p className="muted">
        修改公共目录项的名称需经审核后对所有引用课程生效；只改本课可改选或新建并绑定本课。
      </p>
      <TaxonomyForm
        selections={selections}
        categoryChoices={categoryChoices}
        tagChoices={tagChoices}
        activeTags={activeTags}
        selectedCategory={selectedCategory}
        busy={persistence.busy}
      />
      <TaxonomyFooter
        error={persistence.error}
        conflict={persistence.conflict}
        status={persistence.status}
        busy={persistence.busy}
        onReloadLatest={() => void persistence.reloadLatest()}
        onSave={() => void persistence.save()}
      />
    </section>
  );
}
