/** Every course search request the page sends, public and signed-in, in order. */
export function collectCourseSearches(page) {
  const searches = [];
  page.on("request", (request) => {
    const url = new URL(request.url());
    if (url.pathname === "/api/v1/courses" || url.pathname === "/api/v1/public/courses") {
      // Keep the URL API used by the specs and attach the optional paging header next to it.
      searches.push(
        Object.assign(url, {
          sentIndexVersion: request.headers()["x-course-index-version"],
        }),
      );
    }
  });
  return searches;
}
