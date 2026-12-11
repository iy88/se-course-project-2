// TODO(#82): replace temporary boundary examples with corresponding real module integration coverage.
// Static examples prove the wire shape only. Stateful tests own transaction, retry, and version assertions.
export function fixedBoundaries(examples) {
  const byOperation = new Map(examples.map((item) => [`${item.method} ${item.path}`, item]));
  return ({ method, path, authenticated = true }) => {
    const example = byOperation.get(`${method} ${path}`);
    if (!example) return undefined;
    if (!authenticated && !example.public)
      return { status: 401, body: { code: "UNAUTHENTICATED", message: "请先登录" } };
    return {
      status: example.status,
      ...(example.headers ? { headers: structuredClone(example.headers) } : {}),
      ...(example.response === undefined ? {} : { body: structuredClone(example.response) }),
    };
  };
}
