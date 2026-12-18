import { login, once, id, ids, wait } from "./client.mjs";
import { submit, decide } from "./courses.mjs";

export async function published(path) {
  const teacher = await login("field0");
  return wait(
    path,
    async () => (await teacher(path + "/draft")).published?.publishedContentId,
    540,
  );
}
export async function history(paths) {
  const t = await login("field0");
  await once("老街归档", async () => {
    await published(paths[5]);
    await decide(
      await submit(paths[5], "OFFLINE", "街道改造已经完成，旧观测路线封闭，归档本期课程。"),
    );
  });
  const path = paths[6];
  await once("路网再版", async () => {
    const old = await once("路网初版", () => published(path));
    await once("更新路网", async () => {
      const d = await t(path + "/draft");
      await t(
        path + "/draft",
        {
          name: d.name,
          intro: d.intro + " 第二版增加过街等待时间，请按每个路口等待 45 秒重新估算。",
          draftRevision: d.draftRevision,
        },
        "PUT",
      );
    });
    await decide(
      await submit(path, "UPDATE_PUBLISH", "加入路口等待时间，便于比较直线距离与实际通行成本。"),
    );
    await wait("路网第二版", async () => {
      const current = (await t(path + "/draft")).published?.publishedContentId;
      return current && current !== old;
    });
  });
  await once("路网下线待审", () =>
    submit(path, "OFFLINE", "新学期校门位置调整，申请暂停使用旧底图。"),
  );
}
export async function visits(path, student, n, open = false) {
  const call = await login(student);
  const { courseId, contentId, chapters } = await call(path);
  for (const section of [null, ...chapters.flatMap((c) => c.sections).slice(0, n)]) {
    const sectionId = section?.sectionId;
    const k = student + contentId + (sectionId ?? "首页");
    await once("学习" + k, async () => {
      await call("/learning/visits", { visitId: id(k), courseId, contentId, sectionId });
    });
    if (open && section) {
      const part = path + "/sections/" + sectionId;
      const body = await call(part + "?contentId=" + contentId);
      for (const ref of body.references) {
        await once("阅读" + student + ref.referenceId, async () => {
          await call(
            part +
              "/references/" +
              ref.referenceId +
              "/open?contentId=" +
              contentId +
              "&visitId=" +
              id(student + ref.referenceId),
          );
        });
      }
    }
  }
}
function owner(value) {
  const who = Object.keys(ids).find((k) => ids[k] === value.assignee?.id);
  if (!who) throw Error("无法识别反馈处理人");
  return who;
}
export async function feedback(student, subject, description, action, answer, basis) {
  const user = await login(student);
  const f = await once(description, () => user("/feedbacks", { ...subject, description }));
  const path = "/feedbacks/" + f.feedbackId;
  let who = owner(f);
  let handler = await login(who);
  let revision = f.revision;
  if (action === "pending") return;
  if (["transfer", "assign", "take"].includes(action)) {
    const request = await once(path + "申请移交", () =>
      handler(path + "/assignment", {
        action: "request_transfer",
        reason: "请由负责本节数据复核的老师补充说明。",
        expectedRevision: revision,
      }),
    );
    if (action === "transfer") return;
    const admin = await login("dean");
    const next = who === "field1" ? "field2" : "field1";
    const reassigned = await once(path + "分派", () =>
      admin(path + "/assignment", {
        action: action === "take" ? "take_over" : "reassign",
        ...(action === "take" ? {} : { assigneeId: ids[next] }),
        reason: "由复核人统一核对记录与题意。",
        expectedRevision: request.revision,
      }),
    );
    handler = await login(owner(reassigned));
    revision = reassigned.revision;
  }
  const accepted = await once(path + "受理", () =>
    handler(path + "/acceptance?expectedRevision=" + revision, {}),
  );
  if (action === "working" || action === "take") return;
  await once(path + "回复", async () => {
    await handler(path + "/conclusions", {
      result: answer,
      basis,
      needRevision: action === "revise",
      expectedRevision: accepted.revision,
    });
  });
  if (action === "dispute")
    await once(path + "异议", async () => {
      await user(path + "/disputes", {
        reason: "答复给出了计算方法，但没有解释如何判定异常观测，希望再核对原始记录。",
      });
    });
  return f.feedbackId;
}
export async function mapActivity(path) {
  await visits(path, "field5", 1);
  const { courseId, contentId, chapters } = await (await login("field5"))(path);
  await feedback(
    "field5",
    { targetType: "course", targetId: courseId, type: "course_metadata", contentId },
    "课程简介里提到路口等候时间。往返经过同一路口时，需要算两次吗？",
    "assign",
    "每次过街分别计算。",
    "45 秒是单次过街的平均等待时间，往返共计 90 秒。",
  );
  await feedback(
    "field6",
    {
      targetType: "chapter",
      targetId: chapters[0].chapterId,
      type: "chapter_metadata",
      courseId,
      contentId,
    },
    "章节标题只有步行距离，建议加上时间预算，方便检索第二版的变化。",
    "transfer",
  );
  await feedback(
    "field7",
    {
      targetType: "section",
      targetId: chapters[0].sections[0].sectionId,
      type: "section_content",
      courseId,
      contentId,
    },
    "遇到施工封路时，地图上的直线半径要不要跟着缩小？",
    "take",
  );
}

export async function fieldwork(path, files) {
  const { correction } = await import("./materials.mjs");
  await published(path);
  for (const [index, n] of [4, 3, 2, 1].entries())
    await visits(path, "field" + (index + 5), n, true);
  const student = await login("field5");
  const { courseId, contentId, chapters } = await student(path);
  const chapter = chapters[1];
  const section = chapter.sections[0];
  const material = (i) => ({
    targetType: "material",
    targetId: files[i].versionId,
    type: "material_content",
  });
  const chapterTarget = {
    targetType: "chapter",
    targetId: chapter.chapterId,
    type: "chapter_metadata",
    courseId,
    contentId,
  };
  const sectionTarget = {
    targetType: "section",
    targetId: section.sectionId,
    type: "section_content",
    courseId,
    contentId,
    relatedMaterials: [3, 4].map((i) => ({
      materialId: files[i].materialId,
      materialVersionId: files[i].versionId,
    })),
  };
  await feedback(
    "field5",
    { targetType: "course", targetId: courseId, type: "course_metadata", contentId },
    "课程简介里的 4.8 ℃ 是地面温度还是空气温度？可以标明观测高度吗？",
    "reply",
    "这里指距地面 1.5 米处的空气温度。",
    "三支温度计在相同高度通风遮阳，广场和林下的读数分别为 36.4 ℃ 和 31.6 ℃。",
  );
  await feedback(
    "field6",
    chapterTarget,
    "第二章标题能否明确包含配对观测，便于按实验方法查找？",
    "working",
  );
  await feedback(
    "field7",
    chapterTarget,
    "希望章节标题能突出最后的三分钟汇报，方便提前准备。",
    "pending",
  );
  await feedback(
    "field6",
    sectionTarget,
    "如果有一次洒水车经过，计算温差时要不要去掉这次观测？",
    "dispute",
    "先保留全部六次读数，逐一计算差值。",
    "先做同一时刻的组间比较，再复核峰值。",
  );
  await feedback(
    "field5",
    sectionTarget,
    "换用水岸作参照时，为什么 14 时差值只有 3.3 ℃？",
    "reply",
    "水岸读数高于林下，所以温差缩小。",
    "广场 36.4 ℃ 减去水岸 33.1 ℃，得 3.3 ℃。",
  );
  await feedback(
    "field7",
    material(4),
    "曲线图用英文标记点位，能否给出 A、B、C 的中文图例？",
    "reply",
    "A 是广场，B 是林下，C 是水岸。",
    "第一章的样带示意图与曲线图使用相同字母及配色。",
  );
  await feedback("field8", material(0), "讲义中的模拟数据是否也可以用于比较不同季节？", "transfer");
  const feedbackId = await feedback(
    "field5",
    material(2),
    "记录单里没有填写校准偏差的位置，能否增加基准读数、偏差和复核人？",
    "revise",
    "接受建议，将在记录单中加入专门的复核栏。",
    "偏差需要与仪器编号一起保存，方便复算校正值。",
  );
  await correction(files[2].materialId, feedbackId);
}

export async function reopen(path) {
  await once("风场复审与重新上线", async () => {
    const t = await login("field2");
    const request = await once("风场复审", async () =>
      t(path + "/review-requests", {
        type: "FIRST_PUBLISH",
        draftRevision: (await t(path + "/draft")).draftRevision,
        note: "已按审查意见补充西风判读示例，请复核。",
      }),
    );
    await decide(request);
    await once("风场冬季暂停", async () => {
      await published(path);
      await decide(await submit(path, "OFFLINE", "观测楼冬季维修，暂时关闭楼角观测点。"));
    });
    await once("风场路线调整", async () => {
      const draft = await t(path + "/draft");
      await t(
        path + "/draft",
        {
          name: draft.name,
          intro: draft.intro + " 新学期观测点移至图书馆东南角。",
          draftRevision: draft.draftRevision,
        },
        "PUT",
      );
    });
    await decide(await submit(path, "REPUBLISH", "图书馆新观测点已完成安全检查，恢复教学。"));
    await published(path);
  });
}

// A teacher leaving the wind survey must hand an unresolved question back to administrators.
export async function fallback(path) {
  const student = await login("field8");
  const { courseId, contentId, chapters } = await student(path);
  const receipt = await once("风场问题待交接", () =>
    student("/feedbacks", {
      type: "section_content",
      targetType: "section",
      targetId: chapters[0].sections[0].sectionId,
      courseId,
      contentId,
      description: "图书馆东南角有两处台阶，复测时应站在台阶上还是下方？",
    }),
  );
  const admin = await login("dean");
  await once("风场教师退出", async () => {
    await admin(path + "/maintainers", { add: [], remove: [receipt.assignee.id] }, "PUT");
  });
  await once("风场问题转入管理员队列", async () => {
    await wait(
      "反馈移交",
      async () => (await admin("/feedbacks/" + receipt.feedbackId)).assignee === null,
      10,
    );
  });
}
