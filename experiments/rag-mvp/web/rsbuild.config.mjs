import { defineConfig } from '@rsbuild/core';
import { pluginReact } from '@rsbuild/plugin-react';

export default defineConfig({
  plugins: [pluginReact()],
  source: { entry: { index: './src/main.jsx' } },
  html: { title: 'Project2 RAG 实验台', template: './index.html' },
  performance: { chunkSplit: { strategy: 'split-by-experience' } },
});
