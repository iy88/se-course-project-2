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

const maxPageSize = 100;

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

function normalizeKeyword(value) {
  return (value ?? "").trim().replace(/\s+/gu, " ");
}

function normalizeTagIds(values) {
  return [...new Set(values)].sort();
}

function positiveInteger(value, fallback) {
  if (value === null) return fallback;
  if (!/^[0-9]+$/u.test(value)) return undefined;
  const parsed = Number(value);
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : undefined;
}

function pageSize(value, fallback) {
  const parsed = positiveInteger(value, fallback);
  return parsed !== undefined && parsed <= maxPageSize ? parsed : undefined;
}

function invalid(route, message = "请求参数无效。") {
  return route.fulfill({ status: 400, json: { code: "INVALID_REQUEST", message } });
}

function unexpectedParameter(url, allowed) {
  return [...url.searchParams.keys()].find((name) => !allowed.has(name));
}

function unavailable(route, discovery = false) {
  return route.fulfill({
    status: discovery ? 503 : 500,
    json: {
      code: discovery ? "COURSE_DISCOVERY_UNAVAILABLE" : "COURSE_SEARCH_UNAVAILABLE",
      message: discovery ? "课程目录暂时不可用。" : "暂时无法搜索课程，请重试。",
    },
  });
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

function matchesFilters(item, categoryId, tagIds) {
  return (
    (!categoryId || item.category.categoryId === categoryId) &&
    (tagIds.length === 0 || item.tagIds.some((tag) => tagIds.includes(tag)))
  );
}

function matchesKeyword(item, keyword) {
  return (
    item.name.includes(keyword) ||
    item.intro.includes(keyword) ||
    (keyword === "资料" && item.category.categoryId === categories[0].categoryId)
  );
}

function rankingKey(keyword, query, authenticated) {
  return JSON.stringify([authenticated, keyword, query.categoryId ?? null, query.tagIds]);
}

function buildRanking(context, keyword, query, authenticated) {
  return context.availableCourses
    .filter((item) => matchesFilters(item, query.categoryId, query.tagIds))
    .filter((item) => matchesKeyword(item, keyword))
    .slice(0, 100)
    .map((item) => (authenticated ? sessionItem(item, keyword) : publicItem(item, keyword)));
}

/** Reuses the cached ranking for the same scope and version, or rebuilds it. */
function rankingFor(context, keyword, query, authenticated) {
  const key = rankingKey(keyword, query, authenticated);
  const cached = context.rankings.get(key);
  if (cached !== undefined && cached.indexVersion === context.indexVersion) {
    return cached.items;
  }
  const items = buildRanking(context, keyword, query, authenticated);
  context.rankings.set(key, { indexVersion: context.indexVersion, items });
  return items;
}

function warmRankings(context, keys) {
  for (const key of keys) {
    const [authenticated, keyword, categoryId, tagIds] = JSON.parse(key);
    const items = buildRanking(context, keyword, { categoryId, tagIds }, authenticated);
    context.rankings.set(key, { indexVersion: context.indexVersion, items });
  }
}

function advanceIndex(context, nextCatalogue, warm) {
  const previousKeys = [...context.rankings.keys()];
  context.availableCourses = nextCatalogue;
  context.revision += 1;
  context.indexVersion = `gtest:${context.revision}`;
  context.rankings.clear();
  if (warm) warmRankings(context, previousKeys);
}

function readKeywordQuery(url) {
  const unexpected = unexpectedParameter(
    url,
    new Set(["keyword", "page", "size", "categoryId", "tagIds"]),
  );
  if (unexpected !== undefined) return { error: "关键词搜索参数无效。" };
  const page = positiveInteger(url.searchParams.get("page"), 1);
  const size = pageSize(url.searchParams.get("size"), 12);
  if (page === undefined || size === undefined) {
    return { error: "分页参数无效。" };
  }
  return {
    page,
    size,
    categoryId: url.searchParams.get("categoryId"),
    tagIds: normalizeTagIds(url.searchParams.getAll("tagIds")),
  };
}

function fulfillKeywordPage(route, ranking, page, size, indexVersion, pageResetReason) {
  const start = (page - 1) * size;
  return route.fulfill({
    json: {
      items: ranking.slice(start, start + size),
      page,
      size,
      total: ranking.length,
      hasNext: start + size < ranking.length,
      indexVersion,
      pageResetReason,
    },
  });
}

async function keywordSearch(context, route, url, keyword, authenticated) {
  const query = readKeywordQuery(url);
  if (query.error) {
    return invalid(route, query.error);
  }
  const sentVersion = route.request().headers()["x-course-index-version"];
  const pageResetReason = !sentVersion
    ? "MISSING_INDEX_VERSION"
    : sentVersion !== context.indexVersion
      ? "INDEX_VERSION_CHANGED"
      : undefined;
  const effectivePage = pageResetReason ? 1 : query.page;
  const ranking = rankingFor(context, keyword, query, authenticated);
  const lastPage = Math.max(1, Math.ceil(ranking.length / query.size));
  if (effectivePage > lastPage) {
    return invalid(route, "请求页超出可翻范围。");
  }
  return fulfillKeywordPage(
    route,
    ranking,
    effectivePage,
    query.size,
    context.indexVersion,
    pageResetReason,
  );
}

function listAuthenticatedCatalogue(route, url, matched) {
  const unexpected = unexpectedParameter(url, new Set(["page", "size", "categoryId", "tagIds"]));
  if (unexpected !== undefined) return invalid(route, "课程目录参数无效。");
  const page = positiveInteger(url.searchParams.get("page"), 1);
  const size = pageSize(url.searchParams.get("size"), 12);
  if (page === undefined || size === undefined) {
    return invalid(route, "分页参数无效。");
  }
  const start = (page - 1) * size;
  return route.fulfill({
    json: {
      items: matched.slice(start, start + size).map((item) => publicItem(item)),
      page,
      size,
      total: matched.length,
      hasNext: start + size < matched.length,
    },
  });
}

function listPublicCatalogue(route, url, matched) {
  const unexpected = unexpectedParameter(url, new Set(["cursor", "limit", "categoryId", "tagIds"]));
  if (unexpected !== undefined) return invalid(route, "公开目录只接受游标分页。");
  const limit = pageSize(url.searchParams.get("limit"), 12);
  const cursor = url.searchParams.get("cursor");
  if (limit === undefined) return invalid(route, "分页大小无效。");
  let offset = 0;
  if (cursor !== null) {
    if (!/^[0-9]+$/u.test(cursor)) return invalid(route, "游标无效。");
    offset = Number(cursor);
    if (!Number.isSafeInteger(offset)) return invalid(route, "游标无效。");
  }
  const items = matched.slice(offset, offset + limit).map((item) => publicItem(item));
  const nextCursor = offset + limit < matched.length ? String(offset + limit) : undefined;
  return route.fulfill({
    json: nextCursor === undefined ? { items } : { items, nextCursor },
  });
}

async function listCatalogue(context, route, url, authenticated) {
  const categoryId = url.searchParams.get("categoryId");
  const tagIds = normalizeTagIds(url.searchParams.getAll("tagIds"));
  const matched = context.availableCourses.filter((item) =>
    matchesFilters(item, categoryId, tagIds),
  );
  return authenticated
    ? listAuthenticatedCatalogue(route, url, matched)
    : listPublicCatalogue(route, url, matched);
}

async function waitForSearch(route, milliseconds) {
  if (milliseconds <= 0) return true;
  await new Promise((resolve) => setTimeout(resolve, milliseconds));
  // A superseded request is aborted by the client; it no longer needs a response.
  return route.request().failure() === null;
}

async function search(context, route, authenticated) {
  const url = new URL(route.request().url());
  const keyword = normalizeKeyword(url.searchParams.get("keyword"));
  const { state } = context;
  if (state.failSearch) {
    return unavailable(route, keyword.length === 0);
  }
  const delay = state.delaySearchMs > 0 ? state.delaySearchMs : context.nextDelayMs;
  if (state.delaySearchMs === 0 && context.nextDelayMs > 0) context.nextDelayMs = 0;
  if (!(await waitForSearch(route, delay))) return;
  return keyword.length > 0
    ? keywordSearch(context, route, url, keyword, authenticated)
    : listCatalogue(context, route, url, authenticated);
}

async function attach(context, page) {
  await page.route("**/api/v1/public/course-categories", (route) =>
    route.fulfill({ json: { items: categories } }),
  );
  await page.route("**/api/v1/public/course-tags**", (route) =>
    listTags(route, context.state, context.availableCourses),
  );
  await page.route("**/api/v1/public/course-discovery?**", (route) =>
    listDiscovery(route, context.state, context.availableCourses),
  );
  await page.route("**/api/v1/public/courses?**", (route) => search(context, route, false));
  await page.route("**/api/v1/courses?**", (route) => search(context, route, true));
}

// The option is a course array. No inner helper may reuse this name: a same-named function
// shadowed the option and made `availableCourses.filter` fail for every caller-provided catalogue.
export function createDiscoveryDouble({ empty = false, catalogue = courses } = {}) {
  const context = {
    availableCourses: empty ? [] : catalogue,
    rankings: new Map(),
    indexVersion: "gtest:1",
    revision: 1,
    nextDelayMs: 0,
    state: {
      failSearch: false,
      failDiscovery: false,
      failTags: false,
      delaySearchMs: 0,
      tagNames: { ...tagNames },
    },
  };

  return {
    attach: (page) => attach(context, page),
    failSearch() {
      context.state.failSearch = true;
    },
    failTags() {
      context.state.failTags = true;
    },
    delayNextSearch(milliseconds) {
      context.nextDelayMs = milliseconds;
    },
    indexVersion() {
      return context.indexVersion;
    },
    expireSearches(nextCatalogue = context.availableCourses) {
      // Simulate a cache TTL or eviction at the same index version. The next request rebuilds the
      // ranking and keeps the requested page because the version did not move.
      context.availableCourses = nextCatalogue;
      context.rankings.clear();
    },
    reindex(nextCatalogue = context.availableCourses, { warm = false } = {}) {
      // Simulate a new revision in the same generation. A warm cache models another user having
      // already published the new ranking before this request arrives.
      advanceIndex(context, nextCatalogue, warm);
    },
    renameTag(tagId, name) {
      context.state.tagNames[tagId] = name;
    },
    clearFailures() {
      context.state.failSearch = false;
      context.state.failDiscovery = false;
      context.state.failTags = false;
    },
  };
}
