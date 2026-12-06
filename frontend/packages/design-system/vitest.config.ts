import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    environment: "node",
    include: ["frontend/packages/design-system/test/**/*.test.ts"],
  },
});
