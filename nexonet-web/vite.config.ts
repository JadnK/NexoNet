import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// During development the panel runs on Vite (port 5173) and talks to a local node on 8080.
const target = process.env.NEXONET_API ?? "http://localhost:8080";

export default defineConfig({
  plugins: [react()],
  build: {
    outDir: "build/dist",
    emptyOutDir: true,
    sourcemap: false,
    chunkSizeWarningLimit: 900,
    rollupOptions: {
      output: {
        manualChunks: {
          editor: ["codemirror", "@codemirror/lang-json", "@codemirror/lang-yaml"],
          terminal: ["@xterm/xterm", "@xterm/addon-fit"],
        },
      },
    },
  },
  server: {
    port: 5173,
    proxy: {
      "/api": { target, changeOrigin: false, ws: true },
    },
  },
});
