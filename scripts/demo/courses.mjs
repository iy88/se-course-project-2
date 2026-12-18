import { login, once, id, ids, wait } from "./client.mjs";
const program = [
  [
    "城市热岛调查：从校园出发",
    "同一天、同一所学校，为什么广场和树下会相差 4.8 ℃？跟随三个观测小组，完成从布点、记录到解释温差的全过程。",
    "自然地理",
    ["城市气候", "实地调查"],
  ],
  [
    "河岸步道的无障碍设计",
    "沿一条从校门到水岸的路线，辨识坡度、转角与遮阴造成的出行障碍。",
    "城乡规划",
    ["通行设计", "场地测绘"],
  ],
  [
    "风从哪里来：校园风场",
    "用飘带和简易风向标追踪建筑转角处的气流变化。",
    "大气科学",
    ["局地风", "气流观测"],
  ],
  [
    "一平方米的生物多样性",
    "从两块草地样方出发，练习辨认物种与估算覆盖率。",
    "生态学",
    ["样方调查", "物种丰富度"],
  ],
  [
    "看懂一张降雨过程图",
    "区分降雨强度与累计雨量，解释短历时降雨如何影响径流。",
    "水文学",
    ["降水", "地表径流"],
  ],
  [
    "老街树木的年轮档案",
    "通过街树生长记录，寻找老街改造留下的时间线索。",
    "环境史",
    ["树木年轮", "街区变迁"],
  ],
  [
    "地图上的十五分钟",
    "在步行路网中衡量公共设施的可达性，比较直线半径与沿路距离。",
    "地理信息科学",
    ["路网分析", "公共服务"],
  ],
  [
    "校园噪声地图",
    "选择教室、道路与操场三个声环境，比较不同时间的读数。",
    "环境监测",
    ["声环境", "分贝"],
  ],
];
const chapters = [
  [
    "设计一次可比较的观测",
    [
      [
        "在广场、林下和水岸布点",
        `## 从一个午后的选择开始

下午两点，从教学楼走到图书馆。穿过广场只要三分钟，沿林荫道却要五分钟。**多走两分钟能换来多少降温？**

下图中 A 为硬化广场，B 为连续树冠下的步道，C 为水岸。先独立写下预测，再打开讲义核对观测方法。

@1

### 分组任务

1. 在图上标明每一处遮阴与通风条件。
2. 选择两个点构成对照，说明另一个点能帮助排除哪种解释。
3. 记录仪器到地面的高度，三个组统一为 1.5 米。

@0

> 三处都是校园点位。测得的局地温差不能直接当作整座城市的热岛强度。`,
      ],
      [
        "校准温度计与填写记录单",
        `## 先排除仪器偏差

把三支温度计放在同一处通风的阴影中。五分钟后读数分别为 25.0、25.2、24.9 ℃。以第一支为基准，另外两支的偏差分别是 **+0.2 ℃** 和 **−0.1 ℃**。

下载记录单，给每个点位分配记录员和复核员。统一在整点读数，保留原始值与修正值。

@2

### 异常怎么处理

洒水车刚经过广场时，在备注中写下经过时间。保留这次读数，最后比较包含和去掉它的两条曲线。`,
      ],
    ],
  ],
  [
    "读数、解释与表达",
    [
      [
        "从六次配对读数画出温差曲线",
        `## 同时刻相减

下载这组模拟观测数据，先隐藏最后一列，自己完成一次配对计算。

@3

| 时刻 | 广场 A | 林下 B | A − B |
| --- | --- | --- | --- |
| 08:00 | 24.8 | 24.3 | 0.5 |
| 14:00 | 36.4 | 31.6 | 4.8 |
| 18:00 | 29.7 | 28.4 | 1.3 |

表中单位均为 ℃。在工作表 E2 输入 \`=ROUND(B2-C2,1)\` 并向下填充。比较六个差值，峰值出现在哪个时刻？

@4

**换个参照点。** 14 时水岸为 33.1 ℃，此时 A − C 只有 3.3 ℃。对照点的选择会改变问题的答案。`,
      ],
      [
        "用三张幻灯片讲清证据边界",
        `## 把结论说到证据允许的地方

用下面的课件做三分钟汇报。第一页交代选点，第二页展示曲线，最后一页提出下一轮调查。

@5

- **观察**：14 时，广场空气温度比林下高 4.8 ℃。
- **解释**：树冠遮阴、蒸腾和铺装蓄热都可能贡献温差。
- **局限**：只有一天、三个点，无法分离各因素的影响。

### 课后挑战

为阴天复测设计一张对照表，列出应该保持不变的条件，并提出一项能推翻自己解释的观测结果。`,
      ],
    ],
  ],
];
const labs = [
  null,
  [
    "步行审计",
    "转角处的净宽",
    "选择两条通往水岸的路线。记录轮椅在转角处的最窄通行宽度，标注需要绕行的位置。",
    "比较两条路线多走的距离，解释最短路为什么可能无法通行。",
  ],
  [
    "风向观测",
    "迎风面与背风面",
    "站在楼角两侧，让飘带自由摆动。飘带指向下风侧，风向以风吹来的方向命名。",
    "将三次读数标在平面图上，解释转角附近的偏转。",
  ],
  [
    "布设样方",
    "边界上的植物",
    "用一米长卷尺围起正方形，记录其中每种植物的数量。",
    "统一计入北边和西边的个体，再比较两组计数差异。",
  ],
  [
    "降雨过程",
    "峰值与总量",
    "将每十分钟的雨量按时间排列。六个时段雨量为 1、2、6、4、2、1 毫米。",
    "求一小时总量和最大十分钟雨强，注意单位换算。",
  ],
  [
    "读懂树芯",
    "宽窄变化",
    "按从树皮到髓心的方向依次标出年轮。检查连续窄轮是否出现在道路施工年份。",
    "用附近未施工街区的同树种记录复核判断。",
  ],
  [
    "估计步行距离",
    "被围墙截断的近路",
    "步速按每分钟 80 米计算，十五分钟可走 1200 米。画出半径相同的圆与可达街区。",
    "标出河道、围墙和过街天桥造成的绕行。",
  ],
  [
    "采集声音",
    "同一地点的两次观测",
    "站在相同位置，分别记录上课和下课时段的等效声级。",
    "标注突发噪声，讨论为何不能直接把分贝数作算术平均。",
  ],
];
export async function draft(i, files) {
  const t = await login("field0");
  const [name, intro, category, tags] = program[i];
  const base = "课程" + i;
  const courseId = await once(base, async () => (await t("/courses", { name, intro })).courseId);
  const path = "/courses/" + courseId;
  const read = () => t(path + "/draft");
  const put = async (part, values) =>
    t(path + "/draft/" + part, { draftRevision: (await read()).draftRevision, ...values }, "PUT");
  await once(base + "协作", async () => {
    await t(path + "/maintainers", { add: [1, 2].map((j) => ids["field" + j]), remove: [] }, "PUT");
  });
  await once(base + "分类", async () => {
    const clientRef = id(base + "类"),
      newTags = tags.map((name) => ({ clientRef: id(name), name }));
    await put("taxonomy", {
      category: { clientRef },
      newCategory: { clientRef, name: category },
      tags: newTags.map(({ clientRef }) => ({ clientRef })),
      newTags,
      renameCategory: null,
      renameTags: [],
    });
  });
  const lab = labs[i];
  const plan = i
    ? [[lab[0], [[lab[1], "## " + lab[1] + "\n\n" + lab[2] + "\n\n### 小组练习\n\n" + lab[3]]]]]
    : chapters;
  await once(base + "目录", async () => {
    await put("structure", {
      chapters: plan.map(([title, sections], seq) => ({
        seq,
        title,
        sections: sections.map(([title], seq) => ({ title, seq })),
      })),
    });
  });
  const sections = await once(base + "节标识", async () =>
    (await (await login("dean"))(path + "/draft")).chapters.flatMap((ch) => ch.sections),
  );
  const texts = plan.flatMap((ch) => ch[1].map((s) => s[1]));
  const indices = texts.map((text) => Array.from(text.matchAll(/^@(\d)$/gm), (m) => Number(m[1])));
  if (!i)
    await once(base + "绑定", async () => {
      await put("bindings", {
        bindings: [
          { targetType: "COURSE", materialId: files[6].materialId },
          ...indices.flatMap((refs, j) =>
            refs.map((k) => ({
              targetType: "SECTION",
              targetId: sections[j].sectionId,
              materialId: files[k].materialId,
            })),
          ),
        ],
      });
    });
  for (const [j, { sectionId }] of sections.entries()) {
    await once(base + "正文" + j, async () => {
      const references = [];
      const bodyMarkdown = texts[j].replace(/^@(\d)$/gm, (_, k) => {
        const referenceId = id(base + "引用" + k);
        references.push({
          referenceId,
          logicalFileId: files[k].materialId,
          displayMode: ["PDF", "IMAGE", "DOWNLOAD", "DOWNLOAD", "IMAGE", "DOWNLOAD"][k],
        });
        return '::material{ref="' + referenceId + '"}';
      });
      await put("sections/" + sectionId + "/body", { bodyMarkdown, references });
    });
  }
  return path;
}
export async function submit(
  path,
  type = "FIRST_PUBLISH",
  note = "已完成教学内容与课堂任务编排，请复核。",
) {
  const t = await login("field0");
  return once(path + type, async () =>
    type === "OFFLINE"
      ? t(path + "/offline-requests", { reason: note })
      : t(path + "/review-requests", {
          type,
          draftRevision: (await t(path + "/draft")).draftRevision,
          note,
        }),
  );
}
export async function decide(req, reason) {
  const admin = await login("dean");
  return once(req.requestId + "决定", async () =>
    admin("/review-requests/" + req.requestId + "/decisions", {
      decision: reason ? "REJECT" : "APPROVE",
      targetRevision: req.targetRevision,
      ...(reason ? { reason, requireModification: true, modificationRequirement: reason } : {}),
    }),
  );
}

async function maintenance(i, itemId) {
  const path = "/maintenance-items/" + itemId;
  const step = (who, action, detail = {}, tag = "") =>
    once(itemId + action + tag, async () => {
      const api = await login(who);
      const item = await api(path);
      const result = await api(path + "/actions", {
        action,
        expectedRevision: item.revision,
        ...detail,
      });
      return result.pendingTransfer?.transferId ?? true;
    });
  await step("field0", "CLAIM");
  if (i === 1) {
    await step("field0", "UPDATE_PROGRESS", { progress: "已完成坡道复测，等测绘组核对转角净宽。" });
    await step("field0", "REQUEST_TRANSFER", { targetAccountId: ids.field1 });
  } else {
    const first = await step("field0", "REQUEST_TRANSFER", { targetAccountId: ids.field1 });
    await step("field1", "REJECT_TRANSFER", { transferId: first });
    const second = await step(
      "field0",
      "REQUEST_TRANSFER",
      { targetAccountId: ids.field2 },
      "接替",
    );
    await step("field2", "ACCEPT_TRANSFER", { transferId: second });
    await step("field2", "UPDATE_PROGRESS", { progress: "已复核风向定义，正在补充课堂练习。" });
    const t = await login("field2");
    await once("补充风向练习", async () => {
      const c = "/courses/" + (await t(path)).courseId + "/draft";
      const draft = await t(c);
      const section = c + "/sections/" + draft.chapters[0].sections[0].sectionId + "/body";
      const { bodyMarkdown, references } = await t(section);
      await t(
        section,
        {
          bodyMarkdown: bodyMarkdown + "\n\n**自检**：飘带向东展开，说明风来自西方，应记录为西风。",
          references,
          draftRevision: draft.draftRevision,
        },
        "PUT",
      );
    });
    await step("field2", "COMPLETE", { conclusion: "已补充飘带向东对应西风的自检例题。" });
  }
}
export async function catalog(files) {
  const paths = [];
  for (let i = 0; i < program.length; i++) {
    const path = await draft(i, files);
    paths.push(path);
    if (i === 7) continue;
    const req = await submit(path);
    if (i === 3) continue;
    if (i === 4) {
      await once("撤回降雨课程", async () => {
        await (
          await login("field0")
        )("/review-requests/" + req.requestId + "/withdraw", {});
      });
    } else if (i === 1 || i === 2) {
      const result = await decide(
        req,
        i === 1
          ? "请补录轮椅转弯处的净宽，并附测量草图。"
          : "请补一个飘带朝向与来风方向相反的具体例题。",
      );
      await maintenance(i, result.maintenanceItemId);
    } else await decide(req);
  }
  return paths;
}

export async function handoff() {
  const admin = await login("dean");
  const t = await login("field0");
  const path = await once("交接课堂", async () => {
    const c = await t("/courses", {
      name: "河口潮位读数实习",
      intro: "观察同一根水尺在涨潮和落潮时的刻度，绘制潮位随时间的变化。",
    });
    return "/courses/" + c.courseId;
  });
  await once("潮位目录", async () => {
    await t(
      path + "/draft/structure",
      {
        draftRevision: (await t(path + "/draft")).draftRevision,
        chapters: [{ title: "水尺观测", seq: 0, sections: [{ title: "寻找基准面", seq: 0 }] }],
      },
      "PUT",
    );
  });
  await once("潮位正文", async () => {
    const d = await t(path + "/draft");
    await t(
      path + "/draft/sections/" + d.chapters[0].sections[0].sectionId + "/body",
      {
        draftRevision: d.draftRevision,
        references: [],
        bodyMarkdown:
          "## 起算面与水位\n\n每隔十五分钟记录一次读数。比较两岸记录前，先查明两把水尺的零点是否一致。",
      },
      "PUT",
    );
  });
  const req = await submit(path);
  await once("潮位课程移交管理端", async () => {
    await admin(path + "/maintainers", { add: [], remove: [ids.field0] }, "PUT");
  });
  const { maintenanceItemId } = await decide(
    req,
    "补全水尺零点示意图，复核实习期间的潮汐安全窗口。",
  );
  const item = "/maintenance-items/" + maintenanceItemId;
  await once("指派潮位复核", async () => {
    const { revision } = await admin(item);
    await admin(item + "/actions", {
      action: "ASSIGN_FALLBACK",
      targetAccountId: ids.guest,
      expectedRevision: revision,
    });
  });
}
