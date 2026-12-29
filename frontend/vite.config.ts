/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { readdirSync, readFileSync } from 'node:fs';
import path from 'path';

// Reserve space for public help images before the browser follows a deep link.
// Vite copies public files unchanged, so read the dimensions from their PNG headers.
const helpAssets = path.resolve(__dirname, 'public/help/assets');
const helpImageSizes = Object.fromEntries(readdirSync(helpAssets)
  .filter(name => name.endsWith('.png'))
  .map(name => {
    const png = readFileSync(path.join(helpAssets, name));
    return [`/help/assets/${name}`, { width: png.readUInt32BE(16), height: png.readUInt32BE(20) }];
  }));

export default defineConfig({
  define: { __HELP_IMAGE_SIZES__: helpImageSizes },
  plugins: [react(), {
    name: 'browser-local-vite-origin',
    apply: 'serve',
    config(config) {
      // CLI --port has been merged before this hook; asset URLs must match it.
      return { server: { origin: `http://127.0.0.1:${config.server?.port ?? 3000}` } };
    },
  }],
  // Java deployments replace the entire asset set. Keep all executable code and
  // styles in the initial load so open tabs never need retired release chunks.
  // Measured 2026-11-05: entry JS gzip ~1.75 -> ~2.97 MB (+1.22 MB); all JS
  // stays ~2.98 MB. This trades first-load cost for uninterrupted later navigation.
  // Restore splitting only with cross-release asset retention; see docs/frontend-deployment.md.
  build: {
    cssCodeSplit: false,
    rollupOptions: { output: { inlineDynamicImports: true } },
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, 'src'),
    },
  },
  server: {
    host: '127.0.0.1',
    port: 3000,
    strictPort: true,
    cors: {
      origin: [
        /^https?:\/\/(?:(?:[^:]+\.)?localhost|127\.0\.0\.1|\[::1\])(?::\d+)?$/,
        new URL(process.env.AW_VITE_PAGE_ORIGIN || process.env.AW_LOCAL_API_URL || 'http://localhost:7001').origin,
      ],
    },
    proxy: {
      '/api': {
        target: process.env.AW_LOCAL_API_URL || 'http://localhost:7001',
        changeOrigin: true,
      },
      '/ws': {
        target: (process.env.AW_LOCAL_API_URL || 'http://localhost:7001').replace(/^http/, 'ws'),
        ws: true,
      },
    },
  },
  test: {
    include: ['src/**/*.test.{ts,tsx}'],
    globals: true,
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    // Whole jsdom interaction flows need headroom when sharing the worker pool.
    // Per-step waits and explicitly declared test deadlines keep their own limits.
    testTimeout: 10_000,
    coverage: {
      provider: 'v8',
      reporter: ['text', 'html'],
      // 本仓基线存在既有失败用例，默认 false 会让覆盖率报告永远不落盘。
      reportOnFailure: true,
      // 不设全局阈值：存量覆盖率未知，全局门槛会让构建直接红掉。
      // 增量覆盖率靠 `npm run test:coverage` 的报告逐文件核对。
      exclude: [
        'src/test/**',
        '**/*.test.ts',
        '**/*.test.tsx',
        '**/*.d.ts',
        '**/main.tsx',
      ],
    },
  },
});
