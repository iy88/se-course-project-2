import { useState } from "react";
import {
  defaultGenerationOptionsDraft,
  normalizeOptionsForCapabilities,
  type QaGenerationCapabilities,
  type QaGenerationOptionsDraft,
} from "@project2/api-client";

export function useComposerOptions(
  options: QaGenerationOptionsDraft | undefined,
  onOptionsChange: ((options: QaGenerationOptionsDraft) => void) | undefined,
  capabilities: QaGenerationCapabilities | null | undefined,
) {
  const [internalOptions, setInternalOptions] = useState<QaGenerationOptionsDraft>(
    defaultGenerationOptionsDraft,
  );
  const [optionsOpen, setOptionsOpen] = useState(false);
  const effectiveOptions = normalizeOptionsForCapabilities(
    options ?? internalOptions,
    capabilities,
  );

  function updateOptions(next: QaGenerationOptionsDraft) {
    const normalized = normalizeOptionsForCapabilities(next, capabilities);
    if (options === undefined) setInternalOptions(normalized);
    onOptionsChange?.(normalized);
  }

  return { optionsOpen, setOptionsOpen, effectiveOptions, updateOptions };
}
