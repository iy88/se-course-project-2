import { randomUUID } from "node:crypto";

const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;
const error = (status, code) => ({ status, body: { code, message: code } });

function checkTarget(target, search, available) {
  if (!available) {
    return target.source === "REFERENCE"
      ? error(404, "MATERIAL_NOT_FOUND")
      : error(403, "MATERIAL_OFF_SHELF");
  }
  if (target.source === "DIRECT_LINK") return undefined;
  const version = search.get("contentId");
  if (!version) return error(400, "INVALID_REQUEST");
  return version === target.contentId ? undefined : error(409, "COURSE_CONTENT_CHANGED");
}

export function materialOpenFixture(config) {
  const targets = new Map(config.targets.map(({ path, ...target }) => [path, target]));
  const facts = new Map();
  return {
    targetFor: (path) => targets.get(path),
    committedFacts: () => Array.from(facts.values(), ({ fact }) => ({ ...fact })),
    open(target, search, actorId, available) {
      const invalidTarget = checkTarget(target, search, available);
      if (invalidTarget) return invalidTarget;

      const visitId = search.get("visitId") ?? randomUUID();
      if (!uuid.test(visitId)) return error(400, "INVALID_REQUEST");
      const key = `${actorId}/${visitId}`;
      const previous = facts.get(key);
      if (previous && previous.target !== target) return error(409, "IDEMPOTENCY_CONFLICT");
      if (!previous) {
        facts.set(key, {
          target,
          fact: {
            ...target,
            actorId,
            visitId,
            eventId: randomUUID(),
            actorRoleSnapshot: config.actorRoleSnapshot,
            countsAsStudent: config.countsAsStudent,
            occurredAt: config.occurredAt,
          },
        });
      }
      return {
        status: 302,
        headers: {
          Location: "https://fixture.invalid/object.pdf",
          "Cache-Control": "private, no-store",
        },
      };
    },
  };
}
