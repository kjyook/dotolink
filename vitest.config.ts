import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    projects: [
      {
        test: {
          name: "shared",
          environment: "node",
          include: ["frontend/packages/shared/src/**/*.test.ts"],
        },
      },
      {
        test: {
          name: "web",
          environment: "node",
          include: ["frontend/apps/web/src/**/*.test.{ts,tsx}"],
        },
      },
      {
        test: {
          name: "native",
          environment: "node",
          include: ["frontend/apps/native/src/**/*.test.{ts,tsx}"],
        },
      },
    ],
  },
});
