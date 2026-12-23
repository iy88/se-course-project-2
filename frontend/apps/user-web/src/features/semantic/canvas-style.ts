import type { StylesheetStyle } from "cytoscape";

export const graphStyle: StylesheetStyle[] = [
  {
    selector: "node",
    style: {
      label: "data(label)",
      shape: "round-rectangle",
      width: 192,
      height: 68,
      "background-color": "data(fill)",
      "border-color": "data(stroke)",
      "border-width": 1.8,
      color: "#133f6c",
      "font-family": "system-ui, sans-serif",
      "font-size": 16,
      "font-weight": 600,
      "text-valign": "center",
      "text-halign": "center",
      "text-wrap": "wrap",
      "text-max-width": "170px",
      "line-height": 1.35,
      "underlay-color": "#2b6999",
      "underlay-opacity": 0,
      "underlay-padding": 4,
      "underlay-shape": "round-rectangle",
    },
  },
  {
    selector: "node.section",
    style: {
      width: 182,
      height: 62,
      "font-weight": 500,
    },
  },
  {
    selector: "edge",
    style: {
      width: "mapData(strength, 0.6, 1, 2.4, 4.5)",
      "line-color": "#508ac1",
      "curve-style": "bezier",
    },
  },
  { selector: "edge.local", style: { "line-color": "#338f88" } },
  { selector: "edge.cross", style: { "line-color": "#557ba2", "line-style": "dashed" } },
  {
    selector: "edge.membership",
    style: {
      width: 2,
      "line-color": "#829ab2",
      "line-style": "dotted",
      "target-arrow-shape": "triangle",
      "target-arrow-color": "#728da8",
      "arrow-scale": 1.05,
    },
  },
  {
    selector: "node.hovered",
    style: { "border-color": "#2873be", "border-width": 2.5, "underlay-opacity": 0.12 },
  },
  { selector: ".faded", style: { opacity: 0.35 } },
  {
    selector: "edge.emphasis",
    style: { "line-color": "#2467aa", "target-arrow-color": "#2467aa", width: 3.6 },
  },
  {
    selector: "node.chosen",
    style: {
      "border-width": 3,
      "border-color": "#1757a7",
      "background-color": "#206ac5",
      color: "#fff",
      "underlay-opacity": 0.16,
      "underlay-padding": 6,
    },
  },
];
