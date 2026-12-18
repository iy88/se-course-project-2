import { login, once, ids, renew } from "./client.mjs";
export async function people() {
  const admin = await login("dean");
  await login("review");
  const statements = [
    "负责城市气候学课程，拟带领学生完成校园热岛观测、数据分析与小组汇报。",
    "地理信息实验室教师，负责传感器校准和空间分析，协助指导学生开展实地调查。",
    "申请开设城市生态专题，负责复核实验数据、组织答辩及维护配套讲义。",
    "计划在秋季开设水文实验课，已准备河岸采样方案与雨量计操作规程。",
    "希望开设一门户外观察课，课程安排和授课单位还在联系中。",
  ];
  for (const [i, statement] of statements.entries()) {
    const who = "field" + i;
    const application = await once("申请" + i, async () =>
      (await login(who))("/account/teacher-applications", { statement }),
    );
    if (i === 3) continue;
    await once("审批" + i, async () => {
      const reject = i === 4;
      await admin(
        "/admin/teacher-applications/" +
          application.applicationId +
          (reject ? "/reject" : "/approve"),
        {
          expectedRevision: application.revision,
          ...(reject ? { reason: "请补充授课单位、课程大纲和户外教学安全预案。" } : {}),
        },
      );
      if (!reject) await renew(who);
    });
  }
  for (const i of [8, 9]) {
    const who = "field" + i;
    await once("停用" + i, async () => {
      const me = await (await login(who))("/account/session");
      await admin("/admin/accounts/" + me.accountId + "/disable", {
        expectedRevision: me.revision,
        reason: "校外交流项目结束，暂停原有访问权限。",
      });
    });
    if (i === 8)
      await once("恢复" + i, async () => {
        const path = "/admin/accounts/" + ids[who];
        const a = await admin(path);
        await admin(path + "/enable", {
          expectedRevision: a.revision,
          reason: "已完成返校报到，恢复课程学习权限。",
        });
        await renew(who);
      });
  }
}
