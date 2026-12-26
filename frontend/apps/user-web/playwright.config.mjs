import { appTestConfig } from "../../e2e/support/config.mjs";

const config = appTestConfig(3000);
const regression = config.projects?.find((project) => project.name === "regression");
if (regression) {
  regression.testIgnore = [
    "**/screenshots.spec.mjs",
    "**/qa.spec.mjs",
    "**/qa-scope.spec.mjs",
    "**/qa-attachments.spec.mjs",
    "**/qa-options.spec.mjs",
    "**/qa-usage.spec.mjs",
    "**/qa-screenshots.spec.mjs",
  ];
}
export default config;
