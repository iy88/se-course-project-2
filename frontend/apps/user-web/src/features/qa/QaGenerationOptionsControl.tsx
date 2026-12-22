import { useId } from "react";
import "./qa-generation-options.css";
import type { QaGenerationOptionsControlProps } from "@project2/api-client";
import {
  QA_PROVIDER_DEFAULT,
  supportedThinkingLevels,
  thinkingLevelLabel,
} from "@project2/api-client";

/**
 * Controlled options input for QA-02 mutations. Only capability-declared thinking levels are
 * rendered; omitting a thinking level preserves the provider default. Changes affect only new
 * accepted generations.
 */
export function QaGenerationOptionsControl({
  value,
  capabilities,
  disabled = false,
  onChange,
}: QaGenerationOptionsControlProps) {
  const rewriteId = useId();
  const thinkingId = useId();
  const helpId = useId();
  const levels = supportedThinkingLevels(capabilities);
  const rewriteSupported = capabilities?.queryRewriteEnabledSupported === true;
  const selectedLevel =
    value.thinkingLevel !== null && levels.includes(value.thinkingLevel)
      ? value.thinkingLevel
      : null;

  return (
    <fieldset className="qa-generation-options" aria-describedby={helpId}>
      <legend>生成选项</legend>
      {rewriteSupported ? (
        <label className="qa-option-check" htmlFor={rewriteId}>
          <input
            id={rewriteId}
            type="checkbox"
            checked={value.queryRewriteEnabled}
            disabled={disabled}
            onChange={(event) => onChange({ ...value, queryRewriteEnabled: event.target.checked })}
          />
          <span>查询改写</span>
        </label>
      ) : (
        <p className="qa-option-note">当前模型未声明支持查询改写，保持默认关闭。</p>
      )}
      <label className="qa-option-field" htmlFor={thinkingId}>
        <span>思考档位</span>
        <select
          id={thinkingId}
          value={selectedLevel ?? ""}
          disabled={disabled}
          onChange={(event) =>
            onChange({
              ...value,
              thinkingLevel:
                event.target.value === "" ? null : (event.target.value as (typeof levels)[number]),
            })
          }
        >
          <option value="">{thinkingLevelLabel(QA_PROVIDER_DEFAULT)}</option>
          {levels.map((level) => (
            <option key={level} value={level}>
              {thinkingLevelLabel(level)}
            </option>
          ))}
        </select>
      </label>
      <p id={helpId} className="qa-option-help">
        查询改写默认关闭；开启后会额外调用模型改写或拆分检索问题，可能增加首段等待时间，并产生额外的检索规划
        Token 用量，计入模型用量与额度。
      </p>
      <p className="qa-option-note">
        选项修改只影响下一次新提交（含编辑与重新生成），不会改变正在生成或历史回答的配置。
        {levels.length === 0 ? " 当前模型仅提供供应商默认思考行为。" : ""}
      </p>
    </fieldset>
  );
}
