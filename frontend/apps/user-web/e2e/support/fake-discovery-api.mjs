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
const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu;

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

function expired(route) {
  return route.fulfill({
    status: 410,
    json: {
      code: "SEARCH_SNAPSHOT_EXPIRED",
      message: "搜索结果已失效，请重新搜索。",
    },
  });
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

function newSearchId(context) {
  context.searchSequence += 1;
  return `00000000-0000-4000-8000-${String(context.searchSequence).padStart(12, "0")}`;
}

function buildSnapshot(context, keyword, query, authenticated) {
  const items = context.availableCourses
    .filter((item) => matchesFilters(item, query.categoryId, query.tagIds))
    .filter((item) => matchesKeyword(item, keyword))
    .slice(0, 100)
    .map((item) => (authenticated ? sessionItem(item, keyword) : publicItem(item, keyword)));
  return {
    searchId: newSearchId(context),
    authenticated,
    keyword,
    categoryId: query.categoryId,
    tagIds: query.tagIds,
    items,
  };
}

function sameSnapshot(scope, keyword, query, authenticated) {
  return (
    scope.authenticated === authenticated &&
    scope.keyword === keyword &&
    scope.categoryId === query.categoryId &&
    scope.tagIds.length === query.tagIds.length &&
    scope.tagIds.every((tagId, index) => tagId === query.tagIds[index])
  );
}

/** Keeps only the scope of a ranking whose cache entry expired or was evicted. */
function expiredScope(snapshot) {
  return {
    authenticated: snapshot.authenticated,
    keyword: snapshot.keyword,
    categoryId: snapshot.categoryId,
    tagIds: snapshot.tagIds,
  };
}

function activateSnapshot(context, keyword, query, authenticated) {
  const snapshot = buildSnapshot(context, keyword, query, authenticated);
  context.snapshots.set(snapshot.searchId, snapshot);
  return snapshot;
}

function resolveSnapshot(context, keyword, query, authenticated) {
  if (query.searchId === null) {
    context.rotateOnNextSearch = false;
    return activateSnapshot(context, keyword, query, authenticated);
  }
  const snapshot = context.snapshots.get(query.searchId);
  if (!snapshot) {
    const expiredEntry = context.expiredSnapshots.get(query.searchId);
    if (!expiredEntry || !sameSnapshot(expiredEntry, keyword, query, authenticated)) {
      return undefined;
    }
    // An expired or evicted ranking is a cache miss, not a client error: rebuild the ranking
    // for the same identity and filters, then answer the requested page under a new id.
    context.expiredSnapshots.delete(query.searchId);
    context.rotateOnNextSearch = false;
    return activateSnapshot(context, keyword, query, authenticated);
  }
  if (!sameSnapshot(snapshot, keyword, query, authenticated)) {
    return undefined;
  }
  if (context.rotateOnNextSearch) {
    // A new index revision replaces the live ranking. The old id stops working, but a request
    // holding it is still answered from the new ranking and learns the new id from the page.
    context.rotateOnNextSearch = false;
    context.snapshots.clear();
    return activateSnapshot(context, keyword, query, authenticated);
  }
  return snapshot;
}

function readKeywordQuery(url) {
  const page = positiveInteger(url.searchParams.get("page"), 1);
  const size = pageSize(url.searchParams.get("size"), 12);
  if (page === undefined || size === undefined) {
    return { error: "分页参数无效。" };
  }
  const searchId = url.searchParams.get("searchId");
  if (searchId !== null && !uuidPattern.test(searchId)) {
    return { error: "搜索标识无效。" };
  }
  return {
    page,
    size,
    categoryId: url.searchParams.get("categoryId"),
    tagIds: normalizeTagIds(url.searchParams.getAll("tagIds")),
    searchId,
  };
}

function fulfillKeywordPage(route, snapshot, page, size) {
  const start = (page - 1) * size;
  return route.fulfill({
    json: {
      items: snapshot.items.slice(start, start + size),
      page,
      size,
      total: snapshot.items.length,
      hasNext: start + size < snapshot.items.length,
      searchId: snapshot.searchId,
    },
  });
}

async function keywordSearch(context, route, url, keyword, authenticated) {
  if (url.searchParams.has("cursor") || url.searchParams.has("limit")) {
    return invalid(route, "关键词搜索不接受游标分页。");
  }
  const query = readKeywordQuery(url);
  if (query.error) {
    return invalid(route, query.error);
  }
  const snapshot = resolveSnapshot(context, keyword, query, authenticated);
  if (!snapshot) {
    return expired(route);
  }
  const lastPage = Math.max(1, Math.ceil(snapshot.items.length / query.size));
  if (query.page > lastPage) {
    return invalid(route, "请求页超出可翻范围。");
  }
  return fulfillKeywordPage(route, snapshot, query.page, query.size);
}

function listAuthenticatedCatalogue(route, url, matched) {
  if (url.searchParams.has("searchId")) {
    return invalid(route, "课程目录不接受搜索标识。");
  }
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
  if (
    url.searchParams.has("page") ||
    url.searchParams.has("size") ||
    url.searchParams.has("searchId")
  ) {
    return invalid(route, "公开目录只接受游标分页。");
  }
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

async function search(context, route, authenticated) {
  const url = new URL(route.request().url());
  const keyword = normalizeKeyword(url.searchParams.get("keyword"));
  const { state } = context;
  if (state.failSearch) {
    return unavailable(route, keyword.length === 0);
  }
  if (state.delaySearchMs > 0) {
    await new Promise((resolve) => setTimeout(resolve, state.delaySearchMs));
  } else if (context.nextDelayMs > 0) {
    const delay = context.nextDelayMs;
    context.nextDelayMs = 0;
    await new Promise((resolve) => setTimeout(resolve, delay));
  }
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
    snapshots: new Map(),
    expiredSnapshots: new Map(),
    searchSequence: 0,
    nextDelayMs: 0,
    rotateOnNextSearch: false,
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
    expireSearches() {
      // Simulate the Redis TTL or an eviction: the scope stays verifiable, but the ranking must
      // be rebuilt on the next request instead of rejecting the page with 410.
      for (const snapshot of context.snapshots.values()) {
        context.expiredSnapshots.set(snapshot.searchId, expiredScope(snapshot));
      }
      context.snapshots.clear();
      context.rotateOnNextSearch = false;
    },
    /** Simulates a forged or deleted id, which remains the only 410 path. */
    invalidateSearches() {
      context.snapshots.clear();
      context.expiredSnapshots.clear();
      context.rotateOnNextSearch = false;
    },
    reindex(nextCatalogue = context.availableCourses) {
      context.availableCourses = nextCatalogue;
      context.rotateOnNextSearch = true;
    },
    latestSearchId() {
      return [...context.snapshots.values()].at(-1)?.searchId;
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
