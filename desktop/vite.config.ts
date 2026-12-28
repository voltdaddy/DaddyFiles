import { defineConfig } from "vite";
import solid from "vite-plugin-solid";

export default defineConfig({
  plugins: [solid()],
  clearScreen: false,
  server: { port: 5173, strictPort: true, watch: { ignored: ["**/src-tauri/**"] } },
  // The page only ever runs in the WebView2 of Windows, so nothing is made for old browsers.
  build: { target: "chrome120", assetsInlineLimit: 0 },
});
