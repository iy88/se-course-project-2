import { normalizeCourseKeyword } from "@project2/api-client";
import { useNavigate } from "@tanstack/react-router";
import { useEffect, useState, type FormEvent } from "react";
import { CourseSearchControls, SearchHeading, toggleTag } from "../components/CourseSearchFilters";
import { CourseSearchResults } from "../components/CourseSearchResults";
import { useCourseSearch } from "../hooks/use-course-search";

type Props = { category?: string; keyword: string; tagIds: readonly string[] };

export function CoursesPage({ category, keyword, tagIds }: Props) {
  const navigate = useNavigate();
  const search = useCourseSearch({ category, keyword, tagIds });
  const [term, setTerm] = useState(keyword);

  useEffect(() => {
    setTerm(keyword);
  }, [keyword]);

  function updateSearch(next: { category?: string; keyword?: string; tagIds?: readonly string[] }) {
    const nextCategory = "category" in next ? next.category : category;
    // Selected tags belong to the current category's options, so a category switch starts clean.
    const selectedTags = nextCategory === category ? (next.tagIds ?? tagIds) : [];
    void navigate({
      to: "/courses",
      search: {
        category: nextCategory,
        keyword: "keyword" in next ? next.keyword : keyword,
        tagIds: selectedTags.length ? [...selectedTags] : undefined,
      },
    });
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    updateSearch({ keyword: normalizeCourseKeyword(term) || undefined });
  }

  function selectPage(target: number) {
    search.goTo(target, search.nextCursor === undefined ? [] : [search.nextCursor]);
  }

  return (
    <section className="page course-search-page">
      <SearchHeading
        name={search.selectedCategory?.name}
        keyword={normalizeCourseKeyword(keyword)}
        anonymous={search.anonymous}
      />
      <CourseSearchControls
        term={term}
        onTermChange={setTerm}
        onSubmit={submit}
        category={category}
        categories={search.categories}
        onCategoryChange={(category) => updateSearch({ category })}
        tagIds={tagIds}
        onToggleTag={(tagId) => updateSearch({ tagIds: toggleTag(tagIds, tagId) })}
      />
      <CourseSearchResults
        sessionStatus={search.sessionStatus}
        results={search.results}
        items={search.items}
        summary={search.summary}
        page={search.page}
        lastPage={search.lastPage}
        onSelect={selectPage}
      />
    </section>
  );
}
