import { invitations, login, once, wait } from "./client.mjs";
import { people } from "./people.mjs";
import { materials, available, governance } from "./materials.mjs";
import { catalog, handoff } from "./courses.mjs";
import { history, mapActivity, fieldwork, reopen, fallback } from "./activity.mjs";

async function run() {
  await people();
  invitations();
  await login("guest");
  const files = await materials();
  await once("课堂原件发布", async () => {
    for (const f of files.slice(0, 7)) await available(f);
  });
  const paths = await catalog(files);
  await handoff();
  await history(paths);
  await mapActivity(paths[6]);
  await governance(files);
  await reopen(paths[2]);
  await fieldwork(paths[0], files);
  await fallback(paths[2]);
  await once("通知送达", async () => {
    for (const who of [
      "dean",
      "review",
      "field0",
      "field1",
      "field2",
      "guest",
      "field5",
      "field6",
      "field7",
    ]) {
      const api = await login(who);
      const count = await wait(
        who + " 的通知",
        async () => (await api("/notifications/unread-count")).unreadCount,
      );
      console.log(who, "未读", count);
    }
  });
  console.log("城市热岛调查", paths[0]);
}
await run();
