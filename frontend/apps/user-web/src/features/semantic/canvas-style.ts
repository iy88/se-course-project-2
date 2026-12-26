import type { StylesheetStyle } from "cytoscape";

export const graphStyle: StylesheetStyle[] = [
  {
    selector: "node",
    style: {
      shape: "round-rectangle",
      width: "data(width)",
      height: "data(height)",
      "background-opacity": 0,
    },
  },
  {
    selector: "edge",
    style: {
      width: "mapData(strength, 0.6, 1, 1.45, 2.7)",
      opacity: 0.78,
      "line-color": "data(color)",
      "curve-style": "straight",
    },
  },
  {
    selector: "edge.arc",
    style: {
      "curve-style": "unbundled-bezier",
      "edge-distances": "node-position",
      "control-point-weights": [0.5],
      "control-point-distances": "data(curve)",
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
    style: { "underlay-color": "#f9fbfe", "underlay-opacity": 1, "underlay-padding": 3.2 },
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
    selector: "edge.dense",
    style: { opacity: 0.23, width: 1.6, "underlay-opacity": 0 },
  },
  {
    selector: "edge.faded",
    style: { opacity: 0.21, "underlay-opacity": 0 },
  },
  {
    selector: "edge.dense.faded",
    style: { opacity: 0.035 },
  },
  {
    selector: "edge.emphasis",
    style: {
      "z-index": 1,
      "underlay-color": "#f9fbfe",
      "underlay-opacity": 1,
      "underlay-padding": 3.2,
      opacity: 1,
      "line-color": "#2467aa",
      "target-arrow-color": "#2467aa",
      width: 2.8,
    },
  },
  {
    selector: "edge.pending, edge.unrouted",
    style: { visibility: "hidden", events: "no" },
  },
];
