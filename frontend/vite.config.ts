import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  optimizeDeps: { include: ['@uiw/react-codemirror', '@codemirror/lang-java', '@codemirror/lang-cpp'] },
  server: {
    port: Number(process.env.RETOLAB_WEB_PORT ?? 5173),
    cors: false,
    headers: {
      'X-Frame-Options': 'DENY',
      'X-Content-Type-Options': 'nosniff',
      'Referrer-Policy': 'no-referrer',
    },
    proxy: {
      '/api': { target: `http://127.0.0.1:${process.env.RETOLAB_API_PORT ?? 8741}`, changeOrigin: true },
    },
  },
});
