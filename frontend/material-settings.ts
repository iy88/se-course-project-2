// Only public numeric settings are injected by Rsbuild.
declare const __MATERIAL_SETTINGS__: {
  readonly pageSize: number;
  readonly pageSizes: readonly number[];
  readonly uploadTimeoutMs: number;
};

export const materialSettings = __MATERIAL_SETTINGS__;
