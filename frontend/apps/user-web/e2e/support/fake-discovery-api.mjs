// Same-origin test double for the public discovery and course search contracts.
// It is deliberately not imported by application code.

const categories = [
  { categoryId: "00000000-0000-4000-8000-000000001001", name: "计算机科学" },
  { categoryId: "00000000-0000-4000-8000-000000001002", name: "数学" },
];

const tagNames = {
  "00000000-0000-4000-8000-000000003001": "数据结构与算法",
  "00000000-0000-4000-8000-000000003002": "系统与网络",
  "00000000-0000-4000-8000-000000003003": "数据库",
  "00000000-0000-4000-8000-000000003004": "数学基础",
  "00000000-0000-4000-8000-000000003005": "软件工程",
  "00000000-0000-4000-8000-000000003006": "编译技术",
};

const courses = [
  course(
    "00000000-0000-4000-8000-000000002001",
    "数据结构",
    "从数组到图，建立算法基础。",
    categories[0],
    ["00000000-0000-4000-8000-000000003001"],
    "2026-12-01T00:00:00Z",
    0,
  ),
  course(
    "00000000-0000-4000-8000-000000002002",
    "操作系统",
    "进程、内存与文件系统。",
    categories[0],
    ["00000000-0000-4000-8000-000000003002"],
    "2026-12-02T00:00:00Z",
    128,
  ),
  course(
    "00000000-0000-4000-8000-000000002003",
    "计算机网络",
    "从链路到应用层。",
    categories[0],
    ["00000000-0000-4000-8000-000000003001"],
    "2026-12-03T00:00:00Z",
    undefined,
  ),
  course(
    "00000000-0000-4000-8000-000000002004",
    "数据库系统",
    "关系模型、事务与索引。",
    categories[0],
    ["00000000-0000-4000-8000-000000003003", "00000000-0000-4000-8000-000000003005"],
    "2026-12-04T00:00:00Z",
    7,
  ),
  course(
    "00000000-0000-4000-8000-000000002005",
    "编译原理",
    "词法、语法与代码生成。",
    categories[0],
    ["00000000-0000-4000-8000-000000003002", "00000000-0000-4000-8000-000000003006"],
    "2026-12-05T00:00:00Z",
    3,
  ),
  course(
    "00000000-0000-4000-8000-000000002006",
    "线性代数",
    "向量空间与矩阵。",
    categories[1],
    ["00000000-0000-4000-8000-000000003004"],
    "2026-12-06T00:00:00Z",
    21,
  ),
  course(
    "00000000-0000-4000-8000-000000002007",
    "概率论",
    "随机变量与极限定理。",
    categories[1],
    ["00000000-0000-4000-8000-000000003004"],
    "2026-12-07T00:00:00Z",
    12,
  ),
];

export const pagedKeyword = "应用统计";

/** Fourteen courses share a keyword, one page more than the twelve results of a search page. */
export const pagedCatalogue = cataloguePages(14);
export function cataloguePages(length) {
  return Array.from({ length }, (_, index) =>
    course(
      `00000000-0000-4000-8000-${String(index + 1).padStart(12, "0")}`,
      `${pagedKeyword}专题 ${index + 1}`,
      "从数据出发理解统计推断。",
      categories[1],
      index < 9 ? ["00000000-0000-4000-8000-000000003004"] : [],
      "2026-12-08T00:00:00Z",
      index,
    ),
  );
}

/** A catalogue entry; tests pass their own list when they need more courses than the default seven. */
export function course(courseId, name, intro, category, tagIds, firstPublishedAt, studentCount) {
  return { courseId, name, intro, category, tagIds, cover: null, firstPublishedAt, studentCount };
}

function publicItem(item, keyword) {
  return {
    courseId: item.courseId,
    name: item.name,
    intro: item.intro,
    category: item.category,
    tagIds: item.tagIds,
    cover: item.cover,
    ...(keyword
      ? { match: { kind: "COURSE_METADATA", excerpt: `${keyword}出现在课程摘要中` } }
      : {}),
  };
}

function sessionItem(item, keyword) {
  return {
    ...publicItem(item, keyword),
    ...(keyword === "资料"
      ? {
          match: {
            kind: "MATERIAL",
            excerpt: "讲义中的关键段落",
            sectionId: "00000000-0000-4000-8000-000000004001",
            materialId: "00000000-0000-4000-8000-000000005001",
          },
        }
      : {}),
  };
}

async function listTags(route, state, availableCourses) {
  if (state.failTags) {
    return route.fulfill({
      status: 503,
      json: { code: "COURSE_DISCOVERY_UNAVAILABLE", message: "课程标签暂时不可用。" },
    });
  }
  const url = new URL(route.request().url());
  const categoryId = url.searchParams.get("categoryId");
  const limit = Number(url.searchParams.get("limit") ?? "20");
  const offset = Number(url.searchParams.get("cursor") ?? "0");
  if (!Number.isSafeInteger(offset) || offset < 0 || !Number.isSafeInteger(limit) || limit < 1) {
    return route.fulfill({
      status: 400,
      json: { code: "INVALID_REQUEST", message: "游标或分页大小无效。" },
    });
  }
  const tagIds = [
    ...new Set(
      availableCourses
        .filter((item) => !categoryId || item.category.categoryId === categoryId)
        .flatMap((item) => item.tagIds),
    ),
  ].sort();
  const items = tagIds
    .slice(offset, offset + limit)
    .map((tagId) => ({ tagId, name: state.tagNames[tagId] ?? "已选标签" }));
  const nextCursor = offset + limit < tagIds.length ? String(offset + limit) : undefined;
  return route.fulfill({
    json: nextCursor === undefined ? { items } : { items, nextCursor },
  });
}

async function listDiscovery(route, state, availableCourses) {
  if (state.failDiscovery) {
    return route.fulfill({
      status: 503,
      json: { code: "COURSE_DISCOVERY_UNAVAILABLE", message: "课程目录暂时不可用。" },
    });
  }
  const url = new URL(route.request().url());
  const categoryId = url.searchParams.get("categoryId");
  const limit = Number(url.searchParams.get("limit") ?? "4");
  const items = availableCourses
    .filter((item) => item.category.categoryId === categoryId)
    .slice(0, limit)
    .map((item) => {
      const result = publicItem(item);
      delete result.match;
      return item.studentCount === undefined
        ? result
        : { ...result, accessSummary: { studentCount: item.studentCount } };
    });
  return route.fulfill({ json: { items } });
}

export function createDiscoveryDouble({ empty = false, catalogue = courses } = {}) {
  const availableCourses = empty ? [] : catalogue;
  const state = {
    failSearch: false,
    failDiscovery: false,
    failTags: false,
    delaySearchMs: 0,
    tagNames: { ...tagNames },
  };

  async function attach(page) {
    await page.route("**/api/v1/public/course-categories", (route) =>
      route.fulfill({ json: { items: categories } }),
    );
    await page.route("**/api/v1/public/course-tags**", (route) =>
      listTags(route, state, availableCourses),
    );
    await page.route("**/api/v1/public/course-discovery?**", (route) =>
      listDiscovery(route, state, availableCourses),
    );
    await page.route("**/api/v1/public/courses?**", (route) => search(route, false));
    await page.route("**/api/v1/courses?**", (route) => search(route, true));
  }

  async function search(route, authenticated) {
    if (state.failSearch) {
      return route.fulfill({
        status: 500,
        json: { code: "COURSE_SEARCH_UNAVAILABLE", message: "暂时无法搜索课程，请重试。" },
      });
    }
    if (state.delaySearchMs > 0) {
      await new Promise((resolve) => setTimeout(resolve, state.delaySearchMs));
    }
    const url = new URL(route.request().url());
    const keyword = url.searchParams.get("keyword") ?? "";
    const categoryId = url.searchParams.get("categoryId");
    const tagIds = url.searchParams.getAll("tagIds");
    if (keyword.includes("无结果")) {
      return route.fulfill({
        json: authenticated
          ? { items: [], page: 1, size: 12, total: 0, hasNext: false }
          : { items: [] },
      });
    }
    const matched = availableCourses
      .filter((item) => !categoryId || item.category.categoryId === categoryId)
      .filter((item) => tagIds.length === 0 || item.tagIds.some((tag) => tagIds.includes(tag)))
      .filter(
        (item) =>
          !keyword ||
          item.name.includes(keyword) ||
          item.intro.includes(keyword) ||
          (keyword === "资料" && item.category.categoryId === categories[0].categoryId),
      )
      .map((item) => (authenticated ? sessionItem(item, keyword) : publicItem(item, keyword)));
    if (!authenticated) {
      const limit = Number(url.searchParams.get("limit") ?? "12");
      const offset = Number(url.searchParams.get("cursor") ?? "0");
      const items = matched.slice(offset, offset + limit);
      const nextCursor = offset + limit < matched.length ? String(offset + limit) : undefined;
      return route.fulfill({
        json: nextCursor === undefined ? { items } : { items, nextCursor },
      });
    }
    const page = Number(url.searchParams.get("page") ?? "1");
    const size = Number(url.searchParams.get("size") ?? "12");
    return route.fulfill({
      json: {
        items: matched.slice((page - 1) * size, page * size),
        page,
        size,
        total: matched.length,
        hasNext: page * size < matched.length,
      },
    });
  }

  return {
    attach,
    failSearch() {
      state.failSearch = true;
    },
    failTags() {
      state.failTags = true;
    },
    renameTag(tagId, name) {
      state.tagNames[tagId] = name;
    },
    clearFailures() {
      state.failSearch = false;
      state.failDiscovery = false;
      state.failTags = false;
    },
  };
}
