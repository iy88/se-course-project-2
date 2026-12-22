import { modelCallPurposeLabels } from "../model-usage-api";
import type { FormEvent } from "react";
import type { ModelUsageFilters } from "../model-usage-api";
import { modelCallOutcomeLabels } from "../labels";
import {
  outcomeOptions,
  purposeOptions,
  selectField,
  textField,
  windowInputIso,
  windowInputValue,
  modelOptionValue,
  type FilterInput,
  type ModelOption,
} from "../model-usage-window";
import { RefreshButton } from "./RefreshButton";

function selectedModelValue(applied: ModelUsageFilters, options: readonly ModelOption[]) {
  return applied.model
    ? (options.find(
        (option) =>
          option.model === applied.model &&
          (applied.provider === undefined || option.provider === applied.provider),
      )?.value ?? modelOptionValue(applied.provider ?? "", applied.model))
    : "";
}

export function ModelUsageFilterForm({
  applied,
  options,
  formVersion,
  error,
  onSubmit,
  onClear,
  onRefresh,
}: {
  applied: ModelUsageFilters;
  options: readonly ModelOption[];
  formVersion: number;
  error?: string;
  onSubmit: (values: FilterInput) => void;
  onClear: () => void;
  onRefresh: () => void;
}) {
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const selectedValue = data.get("model");
    const selected = options.find((option) => option.value === selectedValue);
    onSubmit({
      from: windowInputIso(data.get("from")),
      to: windowInputIso(data.get("to")),
      provider: selected && selected.provider !== "" ? selected.provider : undefined,
      model: selected ? selected.model : textField(selectedValue),
      purpose: selectField(data.get("purpose"), purposeOptions),
      outcome: selectField(data.get("outcome"), outcomeOptions),
    });
  }

  const selectedModel = selectedModelValue(applied, options);

  return (
    <form
      className="filters"
      key={`${formVersion}:${JSON.stringify(applied)}`}
      onSubmit={submit}
      noValidate
    >
      <label className="field">
        <span>开始时间</span>
        <input type="datetime-local" name="from" defaultValue={windowInputValue(applied.from)} />
      </label>
      <label className="field">
        <span>结束时间</span>
        <input type="datetime-local" name="to" defaultValue={windowInputValue(applied.to)} />
      </label>
      <label className="field">
        <span>模型</span>
        <select name="model" defaultValue={selectedModel}>
          <option value="">全部</option>
          {options.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>用途</span>
        <select name="purpose" defaultValue={applied.purpose ?? ""}>
          <option value="">全部</option>
          {purposeOptions.map((value) => (
            <option key={value} value={value}>
              {modelCallPurposeLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>结果</span>
        <select name="outcome" defaultValue={applied.outcome ?? ""}>
          <option value="">全部</option>
          {outcomeOptions.map((value) => (
            <option key={value} value={value}>
              {modelCallOutcomeLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <div className="filters-actions">
        <button type="submit" className="button button-primary">
          查询
        </button>
        <button type="button" className="button" onClick={onClear}>
          清除
        </button>
      </div>
      <RefreshButton onClick={onRefresh} />
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
    </form>
  );
}
