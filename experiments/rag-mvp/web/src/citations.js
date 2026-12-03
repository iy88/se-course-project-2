const citationPattern = /⟦S\d+:[0-9a-f]{16}⟧/g;
const codeOrLink = new Set(['inlineCode', 'code', 'link', 'linkReference', 'image', 'imageReference', 'html']);

const text = value => ({ type: 'text', value });

function renderedNode(name, props) {
  return { type: name, children: [], data: { hName: name, hProperties: props } };
}

export function citationMarkers(citations) {
  return new Map(citations.filter(source => source.marker).map(source => [source.marker, source.reference]));
}

export function citationText(text, markers, streaming) {
  if (!streaming) return text;
  const start = text.lastIndexOf('⟦');
  if (start === -1) return text;
  const tail = text.slice(start);
  for (const marker of markers.keys()) {
    if (marker.length > tail.length && marker.startsWith(tail)) return text.slice(0, start);
  }
  return text;
}

export function thinkingText(text, markers, streaming) {
  return citationText(text, markers, streaming).replace(citationPattern, marker => {
    const id = markers.get(marker);
    return id ? `[${id}]` : marker;
  });
}

export function remarkCitations({ markers }) {
  return tree => {
    const found = new Set();
    function replace(node) {
      if (codeOrLink.has(node.type)) return [node];
      if (node.children) {
        node.children = node.children.flatMap(replace);
        return [node];
      }
      if (node.type !== 'text') return [node];
      const parts = [];
      let offset = 0;
      for (const match of node.value.matchAll(citationPattern)) {
        const id = markers.get(match[0]);
        if (!id) continue;
        if (match.index > offset) parts.push(text(node.value.slice(offset, match.index)));
        found.add(id);
        parts.push(renderedNode('rag-citation', { 'data-citation-id': id }));
        offset = match.index + match[0].length;
      }
      if (!parts.length) return [node];
      if (offset < node.value.length) parts.push(text(node.value.slice(offset)));
      return parts;
    }
    replace(tree);
    if (found.size) tree.children.push(renderedNode('rag-citation-list', { 'data-citation-ids': [...found].join(' ') }));
  };
}

export function filesForCitations(ids, references) {
  const files = new Map();
  for (const id of new Set(ids)) {
    const citation = references.get(id);
    if (!citation) continue;
    if (!files.has(citation.fileKey)) files.set(citation.fileKey, { citations: [] });
    files.get(citation.fileKey).citations.push(citation);
  }
  return files;
}
