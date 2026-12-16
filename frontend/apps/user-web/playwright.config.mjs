import { appTestConfig } from "../../e2e/support/config.mjs";

const config = appTestConfig(3000);
const regression = config.projects?.find((project) => project.name === "regression");
if (regression) {
  regression.testIgnore = ["**/screenshots.spec.mjs", "**/material-picker.spec.mjs"];
}
export default config;
