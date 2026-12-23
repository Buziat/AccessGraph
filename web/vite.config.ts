import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [react()],
  // During development, Vite serves the page and passes API requests to the Java server.
  server: { proxy: { '/api': 'http://localhost:8080' } },
});
