const paths = {
  插入资料: "M20 11 11 20a6 6 0 0 1-8-8l10-10a4 4 0 0 1 6 6L9 18a2 2 0 0 1-3-3l9-9",
  所见即所得: "M14 5 19 10 M4 15 16 3a2 2 0 0 1 3 0l2 2a2 2 0 0 1 0 3L9 20l-6 1z M14 21h7",
  源码: "M7 6 2 12l5 6 M17 6l5 6-5 6 M14 4l-4 16",
  预览: "M2 12q10-16 20 0-10 16-20 0z M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0",
  撤销: "M9 5 4 10l5 5M5 10h9a6 6 0 0 1 6 6v3",
  重做: "M15 5l5 5-5 5M19 10h-9a6 6 0 0 0-6 6v3",
  正文: "M20 4H9a5 5 0 0 0 0 10h2M11 4v16M16 4v16",
  "标题 1": "M3 5v14M13 5v14M3 12h10M17 13l3-2v9",
  "标题 2": "M2 5v14M12 5v14M2 12h10M16 13a2.7 2.7 0 1 1 5 1l-5 6h6",
  "标题 3": "M2 5v14M12 5v14M2 12h10M16 11h5l-4 4a2.7 2.7 0 1 1-1 4",
  粗体: "M6 4h7a4 4 0 0 1 0 8H6zM6 12h8a4 4 0 0 1 0 8H6z",
  斜体: "M10 4h10M4 20h10M15 4 9 20",
  行内代码: "m8 6-6 6 6 6m8-12 6 6-6 6",
  链接: "M10 14l4-4M9 8 12 5a5 5 0 0 1 7 7l-3 3M15 16l-3 3a5 5 0 0 1-7-7l3-3",
  项目符号列表: "M9 6h12M9 12h12M9 18h12M3 6h1M3 12h1M3 18h1",
  编号列表: "M10 6h11M10 12h11M10 18h11M3 5l2-1v5M3 15a1.6 1.6 0 1 1 3 1l-3 4h3",
  减少缩进: "M3 4h18M3 20h18M12 9h9M12 15h9M7 9l-4 3 4 3",
  增加缩进: "M3 4h18M3 20h18M12 9h9M12 15h9M3 9l4 3-4 3",
  引用: "M3 6h7v7q0 4-5 6l-1-2q3-2 3-4H3zM14 6h7v7q0 4-5 6l-1-2q3-2 3-4h-4z",
  代码块: "M5 3h14q2 0 2 2v14q0 2-2 2H5q-2 0-2-2V5q0-2 2-2M10 9l-3 3 3 3M14 9l3 3-3 3",
  分隔线: "M3 12h18M6 6h12M6 18h12",
};

export type EditorAction = keyof typeof paths;

// The enclosing button supplies the accessible name and localized tooltip.
export function EditorIcon({ name }: { name: EditorAction }) {
  return (
    <svg
      aria-hidden="true"
      viewBox="0 0 24 24"
      width="19"
      height="19"
      fill="none"
      stroke="currentColor"
      strokeWidth={name === "粗体" ? 3 : 1.85}
      strokeLinecap="round"
      strokeLinejoin="round"
    >
      <path d={paths[name]} />
    </svg>
  );
}
