// Only public numeric settings are injected by Rsbuild. The upload timeout is an idle window
// without upload progress or a response, not a cap on the total transfer duration.
declare const __MATERIAL_SETTINGS__: {
  readonly pageSize: number;
  readonly pageSizes: readonly number[];
  readonly uploadTimeoutMs: number;
};

export const materialSettings = __MATERIAL_SETTINGS__;
