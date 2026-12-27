import assert from "node:assert/strict";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import {
  planBackendInstances,
  readBackendPort,
  readSupervisorSettings,
} from "../config.mjs";

function fixture(contents) {
  const directory = mkdtempSync(join(tmpdir(), "project2-dev-config-"));
  const path = join(directory, "fixture.settings");
  writeFileSync(path, contents);
  return { path, remove: () => rmSync(directory, { recursive: true, force: true }) };
}

test("configured plan allocates two API, two worker, and one scheduler instance", () => {
  const file = fixture(
    "APP_BACKEND_PORT=18120\nAPP_ENV=dev\nAPI_INSTANCE_COUNT=2\nWORKER_INSTANCE_COUNT=2\n",
  );
  try {
    const settings = readSupervisorSettings(file.path, {});
    assert.equal(settings.apiInstanceCount, 2);
    assert.equal(settings.workerInstanceCount, 2);
    assert.deepEqual(settings.instances, [
      { name: "api-1", role: "api", instance: 1, port: 18120 },
      { name: "api-2", role: "api", instance: 2, port: 18121 },
      { name: "worker-1", role: "worker", instance: 1, port: 18122 },
      { name: "worker-2", role: "worker", instance: 2, port: 18123 },
      { name: "scheduler-1", role: "scheduler", instance: 1, port: 18124 },
    ]);
  } finally {
    file.remove();
  }
});

test("environment counts override file counts and remain adjustable", () => {
  const file = fixture(
    "APP_BACKEND_PORT=18200\nAPI_INSTANCE_COUNT=3\nWORKER_INSTANCE_COUNT=4\n",
  );
  try {
    const fromFile = readSupervisorSettings(file.path, {});
    assert.deepEqual(
      fromFile.instances.map(({ name, port }) => [name, port]),
      [
        ["api-1", 18200],
        ["api-2", 18201],
        ["api-3", 18202],
        ["worker-1", 18203],
        ["worker-2", 18204],
        ["worker-3", 18205],
        ["worker-4", 18206],
        ["scheduler-1", 18207],
      ],
    );
    const overridden = readSupervisorSettings(file.path, {
      API_INSTANCE_COUNT: "1",
      WORKER_INSTANCE_COUNT: "1",
    });
    assert.deepEqual(
      overridden.instances.map(({ name, port }) => [name, port]),
      [
        ["api-1", 18200],
        ["worker-1", 18201],
        ["scheduler-1", 18202],
      ],
    );
  } finally {
    file.remove();
  }
});

test("invalid counts and missing or conflicting ports are rejected", () => {
  const file = fixture("APP_BACKEND_PORT=18300\n");
  try {
    assert.equal(readBackendPort(file.path), 18300);
    for (const value of [undefined, "0", "-1", "1.5", "abc", ""]) {
      assert.throws(
        () => readSupervisorSettings(file.path, { API_INSTANCE_COUNT: value }),
        /API_INSTANCE_COUNT must be a positive integer/,
      );
      assert.throws(
        () => readSupervisorSettings(file.path, { API_INSTANCE_COUNT: "2", WORKER_INSTANCE_COUNT: value }),
        /WORKER_INSTANCE_COUNT must be a positive integer/,
      );
    }
    assert.throws(
      () => planBackendInstances(3000, 2, 2),
      /conflicts with a local development port/,
    );
    assert.throws(
      () => planBackendInstances(2999, 2, 2),
      /api-2 port conflicts with a local development port/,
    );
    assert.throws(
      () => planBackendInstances(65535, 2, 2),
      /exceed 65535/,
    );
  } finally {
    file.remove();
  }
  const missing = fixture("APP_ENV=dev\n");
  try {
    assert.throws(
      () => readSupervisorSettings(missing.path, {}),
      /Could not read settings|APP_BACKEND_PORT/,
    );
  } finally {
    missing.remove();
  }
});
