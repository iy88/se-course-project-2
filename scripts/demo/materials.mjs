import { readFileSync } from "node:fs";
import { ids, login, once, wait } from "./client.mjs";
const office = "application/vnd.openxmlformats-officedocument.";
const mime = {
  pdf: "application/pdf",
  png: "image/png",
  jpg: "image/jpeg",
  docx: office + "wordprocessingml.document",
  xlsx: office + "spreadsheetml.sheet",
  pptx: office + "presentationml.presentation",
};
const library = [
  ["guide.pdf", "同一时刻，哪里更热？"],
  ["sites.jpg", "广场到水岸的观测样带"],
  ["field.docx", "微气候现场记录单"],
  ["observations.xlsx", "校园三点同步气温记录"],
  ["curve.png", "六个时刻的气温变化"],
  ["seminar.pptx", "从一条样带到城市热岛"],
  ["safety.pdf", "高温观测安全简报"],
  ["scale.pdf", "尺度与参照站选择", "pending"],
  ["wind.pdf", "辨别来风方向", "reject"],
  ["cloud.pdf", "云量记录与修订", "withdraw"],
  ["archive.docx", "旧广场观测点交接单"],
  ["permit.docx", "夜间观测值班表"],
  ["draft.docx", "暴雨后样地复测计划", "draft"],
  ["windlog.docx", "风向记录卡"],
];
export async function materials() {
  const teacher = await login("field0");
  const review = await login("review");
  const files = [];
  for (const [fileName, name, stage] of library) {
    const data = readFileSync(new URL("./assets/" + fileName, import.meta.url));
    const file = { fileName, mediaType: mime[fileName.split(".")[1]], sizeBytes: data.length };
    const created = await once("上传" + fileName, async () => {
      const { materialId, versionId, upload } = await teacher("/materials", {
        name,
        versionNote: "校园微气候调查 · " + name + "（课堂版）",
        file,
      });
      return uploadFile(teacher, data, materialId, versionId, upload);
    });
    files.push(created);
  }
  for (const [i, [fileName, name, stage]] of library.entries()) {
    const { versionId, materialId } = files[i];
    if (stage === "draft") continue;
    const path = "/material-versions/" + versionId;
    await once("送审" + fileName, async () => {
      await wait(name, async () => {
        const v = (await teacher("/materials/" + materialId + "/management")).versions.find(
          (v) => v.versionId === versionId,
        );
        if (v.file.extractionState === "FAILED") throw Error(name + " 提取失败");
        return v.file.extractionState === "READY";
      });
      await teacher(path + "/submit", {});
    });
    if (stage === "pending") continue;
    await once("审阅" + fileName, async () => {
      if (stage === "withdraw")
        return void (await teacher(path + "/withdraw", {
          reason: "补录观测时段的云量变化后再提交。",
        }));
      const reject = stage === "reject";
      await review("/material-reviews/" + versionId + "/decision", {
        decision: reject ? "REJECT" : "APPROVE",
        reason: reject
          ? "缺少风向标读数示意图，请补充箭头说明。"
          : "已核对课堂使用范围、单位及文件内容。",
      });
    });
  }
  return files;
}

async function uploadFile(teacher, data, materialId, versionId, upload) {
  const url = new URL(upload.putUrl);
  if (url.protocol !== "https:" || !url.hostname.endsWith(".aliyuncs.com"))
    throw Error("请检查 OSS 地址");
  const r = await fetch(url, {
    method: "PUT",
    body: data,
    headers: upload.requiredHeaders,
    redirect: "error",
  }).catch(() => null);
  if (!r?.ok) throw Error("OSS 上传失败 " + r?.status);
  await teacher("/material-files/" + upload.fileId + "/confirm", { uploadId: upload.uploadId });
  return { materialId, versionId, fileId: upload.fileId };
}

export async function available({ materialId, versionId }) {
  const api = await login("review");
  return wait("资料发布 " + materialId, async () => {
    const m = await api("/materials/" + materialId + "/management");
    const v = m.versions.find((x) => x.versionId === versionId);
    if (["PUBLICATION_FAILED", "PUBLICATION_INVALIDATED"].includes(v?.status))
      throw Error(m.name + " " + v.status);
    return m.currentAvailableVersionId === versionId;
  });
}

export async function governance(files) {
  const teacher = await login("field0");
  const admin = await login("review");
  const retire = async (i, decision, reason) => {
    const key = "下架" + i + decision;
    await once(key, async () => {
      await available(files[i]);
      const { request, impact } = await once(key + "申请", () =>
        teacher("/materials/" + files[i].materialId + "/takedown-requests", { reason }),
      );
      const path = "/takedown-requests/" + request.requestId;
      if (decision === "withdraw") {
        await teacher(path + "/withdraw", {});
        return;
      }
      const { fingerprint } = impact;
      await once(key + "确认", async () => {
        await teacher(path + "/confirmation", { fingerprint });
      });
      if (decision !== "pending")
        await admin(path + "/decisions", {
          decision,
          fingerprint,
          reason:
            decision === "REJECT"
              ? "现有记录仍适用于教学，请先补充适用范围。"
              : "旧点位停用，归档本版。",
        });
    });
  };
  await retire(10, "APPROVE", "原喷泉周边已围挡，旧点位不再开放。");
  await retire(11, "pending", "夜间入场时间变更，需重新确认安排。");
  await retire(13, "withdraw", "误将风向卡当作风速表，撤回申请。");
  await retire(13, "REJECT", "申请整合风速与风向记录卡。");
  await once("风向卡交接", async () => {
    await admin(
      "/materials/" + files[13].materialId + "/maintainer",
      { accountId: ids.field2, reason: "风场课程恢复开放，由沈禾接手观测卡修订。" },
      "PUT",
    );
  });
  await once("限制新增绑定", async () => {
    await admin(
      "/materials/" + files[13].materialId + "/restriction",
      { restrictNewBinding: true },
      "PUT",
    );
  });
}

export async function correction(materialId, feedbackId) {
  const teacher = await login("field0");
  const review = await login("review");
  const fileName = "corrected.docx",
    data = readFileSync(new URL("./assets/" + fileName, import.meta.url));
  const file = { fileName, mediaType: mime.docx, sizeBytes: data.length };
  const revised = await once("记录单校正栏", async () => {
    const { versionId, upload } = await teacher("/materials/" + materialId + "/versions", {
      file,
      versionNote: "根据学生反馈，新增基准读数、仪器偏差和复核人栏。",
    });
    return uploadFile(teacher, data, materialId, versionId, upload);
  });
  const { versionId } = revised;
  await once("关联反馈送审", async () => {
    await wait(
      "修订版提取",
      async () =>
        (await teacher("/materials/" + materialId + "/management")).versions.find(
          (v) => v.versionId === versionId,
        ).file.extractionState === "READY",
    );
    await teacher("/material-versions/" + versionId + "/submit", { feedbackId });
  });
  await once("修订通过", async () => {
    await review("/material-reviews/" + versionId + "/decision", {
      decision: "APPROVE",
      reason: "校正公式与偏差示例一致，保留原始读数。",
    });
  });
  await available(revised);
}
