import type { StylesheetStyle } from "cytoscape";
import { CARD, SECTION } from "./routing";

export const graphStyle: StylesheetStyle[] = [
  {
    selector: "node",
    style: {
      label: "data(label)",
      shape: "round-rectangle",
      ...CARD,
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
      ...SECTION,
      "font-weight": 500,
    },
  },
  {
    selector: "edge",
    style: {
      width: "mapData(strength, 0.6, 1, 1.9, 3.7)",
      opacity: 0.8,
      "line-color": "#508ac1",
      "curve-style": "straight",
    },
  },
  {
    selector: "edge.routed",
    style: {
      "curve-style": "round-segments",
      "edge-distances": "node-position",
      "segment-weights": "data(weights)",
      "segment-distances": "data(distances)",
      "segment-radii": [14],
    },
  },
  {
    selector: "edge.similar, edge.local, edge.cross",
    style: { "underlay-color": "#f5f9fd", "underlay-opacity": 1, "underlay-padding": 3.8 },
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
    selector: "edge.faded",
    style: { opacity: 0.21, "underlay-opacity": 0 },
  },
  {
    selector: "edge.emphasis",
    style: {
      "z-index": 1,
      opacity: 1,
      "line-color": "#2467aa",
      "target-arrow-color": "#2467aa",
      width: 3.6,
    },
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
