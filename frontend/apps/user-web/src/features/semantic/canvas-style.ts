import type { StylesheetStyle } from "cytoscape";

export const graphStyle: StylesheetStyle[] = [
  {
    selector: "node",
    style: {
      label: "data(label)",
      shape: "round-rectangle",
      width: 178,
      height: 60,
      "background-color": "data(fill)",
      "border-color": "data(stroke)",
      "border-width": 1.6,
      color: "#133f6c",
      "font-family": "system-ui, sans-serif",
      "font-size": 15,
      "font-weight": 600,
      "text-valign": "center",
      "text-halign": "center",
      "text-wrap": "wrap",
      "text-max-width": "165px",
      "line-height": 1.35,
      "underlay-color": "#2b6999",
      "underlay-opacity": 0.065,
      "underlay-padding": 4,
      "underlay-shape": "round-rectangle",
    },
  },
  {
    selector: "node.section",
    style: {
      width: 164,
      height: 54,
      "font-size": 14,
      shape: "round-rectangle",
      "border-style": "dashed",
    },
  },
  {
    selector: "edge",
    style: {
      width: "mapData(strength, 0.6, 1, 2, 4.5)",
      "line-color": "#6197c9",
      "curve-style": "bezier",
    },
  },
  { selector: "edge.local", style: { "line-color": "#36988f" } },
  { selector: "edge.cross", style: { "line-color": "#557ba2", "line-style": "dashed" } },
  {
    selector: "edge.membership",
    style: { width: 1.8, "line-color": "#8296a9", "line-style": "dotted" },
  },
  { selector: ".faded", style: { opacity: 0.35 } },
  { selector: "edge.emphasis", style: { "line-color": "#2467aa", width: 3.5 } },
  {
    selector: "node.chosen",
    style: {
      "border-width": 3,
      "border-color": "#194f88",
      "underlay-opacity": 0.16,
      "underlay-padding": 6,
    },
  },
];
