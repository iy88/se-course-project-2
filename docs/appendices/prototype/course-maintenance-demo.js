/*
Version: 0.1.0
Version-Datetime: 2026-12-01T16:39:42+08:00
*/
(() => {
  const workspace = document.querySelector("[data-course-workspace]");
  if (!workspace) return;

  const teacher = "张老师";
  const colleague = "李老师";
  const admin = "王管理员";
  const role = workspace.querySelector("[data-demo-role]");
  const scenario = workspace.querySelector("[data-demo-scenario]");
  const status = workspace.querySelector("[data-demo-status]");
  const notice = workspace.querySelector("[data-demo-notice]");
  const actions = workspace.querySelector("[data-demo-actions]");
  const history = workspace.querySelector("[data-demo-history]");
  const learner = "学生";
  const snapshots = workspace.querySelector("[data-demo-snapshots]");
  const state = {};

  function record(actor, action, detail) {
    state.history.push([new Date().toLocaleTimeString("zh-CN"), actor, action, detail]);
  }

  function reset(value, reason = "关联资料已撤下，请检查草稿绑定后重新送审。") {
    state.owner = "";
    state.invitee = "";
    state.complete = false;
    state.maintainers = value === "fallback" ? [] : [teacher, colleague];
    state.history = [];
    state.reason = reason;
    record("系统", "创建修改待办", state.maintainers.length ? "进入课程共享处理池" : "没有维护人，转入管理员待处理列表");
    render();
  }

  function action(label, onClick) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "btn ghost";
    button.textContent = label;
    button.addEventListener("click", () => {
      onClick();
      render();
      status.focus();
    });
    actions.append(button);
  }

  function render() {
    const actor = role.value;
    workspace.querySelector("[data-demo-maintainers]").textContent = state.maintainers.length ? `维护人：${state.maintainers.join("、")}` : "暂无课程维护人";
    const maintainer = state.maintainers.includes(actor);
    const canView = actor === admin || maintainer;
    snapshots.hidden = !canView;
    history.closest("[data-history-region]").hidden = !canView;
    workspace.querySelector("[data-demo-reason]").textContent = canView ? state.reason : "";
    actions.replaceChildren();
    history.replaceChildren();

    if (!canView) {
      status.textContent = actor === learner ? "学生仅可查看当前开放内容。" : "该教师没有此课程的维护关系。";
      notice.textContent = "";
      return;
    }

    const location = state.maintainers.length ? "课程共享处理池" : "管理员待处理列表";
    status.textContent = state.complete ? `已办结 · 负责人：${state.owner}` :
      state.owner ? `处理中 · 负责人：${state.owner}` : `待接手 · ${location}`;
    notice.textContent = state.invitee === actor ? `${state.owner} 请求你接手该事项。` :
      !state.complete && !state.owner && (maintainer || (actor === admin && !state.maintainers.length)) ?
        `站内提醒：${location}有一条修改待办。` : "";

    for (const entry of state.history) {
      const row = history.insertRow();
      for (const value of entry) row.insertCell().textContent = value;
    }
    if (state.complete) return;
    if (!state.owner) {
      action("接手", () => {
        state.owner = actor;
        record(actor, "接手", `${location} → ${actor}`);
      });
    }
    if (state.invitee === actor) {
      action("接受移交", () => {
        record(actor, "接受移交", `${state.owner} → ${actor}`);
        state.owner = actor;
        state.invitee = "";
      });
      action("拒绝移交", () => {
        record(actor, "拒绝移交", `仍由${state.owner}处理`);
        state.invitee = "";
      });
    }
    if (state.owner !== actor) return;
    if (state.invitee) {
      action("撤回移交请求", () => {
        record(actor, "撤回移交请求", `撤回发给${state.invitee}的请求`);
        state.invitee = "";
      });
    } else {
      for (const recipient of state.maintainers.filter(name => name !== actor && name !== admin)) {
        action(`指定移交给${recipient}`, () => {
          state.invitee = recipient;
          record(actor, "请求移交", `已提醒${recipient}，确认前仍由${actor}处理`);
        });
      }
      action("退回处理池", () => {
        state.owner = "";
        record(actor, "退回处理池", location);
      });
    }
    action("记录核查进度", () => record(actor, "更新进度", "已核查失效资料绑定，待修改课程草稿。"));
    action("办结事项", () => {
      if (state.invitee) record("系统", "关闭移交请求", "事项已办结");
      state.invitee = "";
      state.complete = true;
      record(actor, "办结", "已处理草稿中的失效资料绑定。");
    });
  }

  role.addEventListener("change", render);
  scenario.addEventListener("change", () => reset(scenario.value));
  workspace.querySelector("[data-demo-reset]").addEventListener("click", () => reset(scenario.value));
  document.addEventListener("course-demo-rejection", event => reset(scenario.value, event.detail));
  reset(scenario.value);
})();
