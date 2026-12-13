/** Every course search request the page sends, public and signed-in, in order. */
export function collectCourseSearches(page) {
  const searches = [];
  page.on("request", (request) => {
    const url = new URL(request.url());
    if (url.pathname === "/api/v1/courses" || url.pathname === "/api/v1/public/courses") {
      searches.push(url);
    }
  });
  return searches;
}
