import { useEffect, useState, type FormEvent } from "react";
import type { StatisticsFilters, StatisticsObjectType, StatisticsPeriod } from "../api";
import {
  statisticsObjectTypes,
  statisticsPeriods,
  type StatisticsFilterInput,
} from "../hooks/use-admin-statistics";
import { statisticsObjectTypeLabels, statisticsPeriodLabels } from "../labels";
import { RefreshButton } from "./RefreshButton";

function selectValue<T extends string>(
  value: FormDataEntryValue | null,
  allowed: readonly T[],
): T | undefined {
  return typeof value === "string" && (allowed as readonly string[]).includes(value)
    ? (value as T)
    : undefined;
}

function textValue(value: FormDataEntryValue | null): string | undefined {
  const text = typeof value === "string" ? value.trim() : "";
  return text === "" ? undefined : text;
}

/**
 * The identifier field is enabled only after a type is chosen: the contract reads the two as one
 * object dimension, and a bare identifier cannot name one.
 */
export function StatisticsFilterForm({
  applied,
  formVersion,
  error,
  onSubmit,
  onClear,
  onRefresh,
}: {
  applied: StatisticsFilters;
  formVersion: number;
  error?: string;
  onSubmit: (values: StatisticsFilterInput) => void;
  onClear: () => void;
  onRefresh: () => void;
}) {
  const [period, setPeriod] = useState<StatisticsPeriod>(applied.period);
  const [objectType, setObjectType] = useState<StatisticsObjectType | "">(applied.objectType ?? "");
  const [objectId, setObjectId] = useState(applied.objectId ?? "");

  // Clearing or re-applying the filters must flow back into every field; the form is not remounted.
  useEffect(() => {
    setPeriod(applied.period);
    setObjectType(applied.objectType ?? "");
    setObjectId(applied.objectId ?? "");
  }, [applied, formVersion]);

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    onSubmit({
      period: selectValue(data.get("period"), statisticsPeriods) ?? "7d",
      objectType: selectValue(data.get("objectType"), statisticsObjectTypes),
      objectId: textValue(data.get("objectId")),
    });
  }

  return (
    <form className="filters" onSubmit={submit} noValidate>
      <label className="field">
        <span>周期</span>
        <select
          name="period"
          value={period}
          onChange={(event) => setPeriod(event.currentTarget.value as StatisticsPeriod)}
        >
          {statisticsPeriods.map((value) => (
            <option key={value} value={value}>
              {statisticsPeriodLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>对象类型</span>
        <select
          name="objectType"
          value={objectType}
          onChange={(event) => {
            const next = event.currentTarget.value as StatisticsObjectType | "";
            setObjectType(next);
            // Dropping the type drops its identifier too; a bare identifier is not a dimension.
            if (next === "") setObjectId("");
          }}
        >
          <option value="">全部</option>
          {statisticsObjectTypes.map((value) => (
            <option key={value} value={value}>
              {statisticsObjectTypeLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <label className="field field-wide">
        <span>对象 ID</span>
        <input
          type="text"
          name="objectId"
          value={objectId}
          placeholder="选择对象类型后填写 UUID"
          autoComplete="off"
          spellCheck={false}
          disabled={objectType === ""}
          onChange={(event) => setObjectId(event.currentTarget.value)}
        />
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
