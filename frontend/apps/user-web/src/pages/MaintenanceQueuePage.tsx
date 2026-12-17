import { NavigationIcon } from "@project2/ui/shell";
import { maintenanceErrorMessage } from "@project2/api-client/maintenance";
import { MaintenanceQueueView } from "@project2/ui/maintenance-queue";
import { Link, useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import {
  teacherMaintenanceTabs,
  useMaintenanceIdentity,
  useMaintenanceList,
} from "../features/course-maintenance/hooks";

const pageSize = 20;

export function MaintenanceQueuePage() {
  const navigate = useNavigate();
  const identity = useMaintenanceIdentity();
  const [activeTab, setActiveTab] = useState("shared");
  const [page, setPage] = useState(1);
  const tab =
    teacherMaintenanceTabs.find((entry) => entry.id === activeTab) ?? teacherMaintenanceTabs[0];
  const list = useMaintenanceList(identity, {
    status: tab.status,
    ...(tab.disposition ? { disposition: tab.disposition } : {}),
    page,
    size: pageSize,
  });

  return (
    <section className="page">
      <header className="page-head">
        <Link
          to="/teacher"
          className="navigation-icon-link back-link"
          aria-label="返回教师工作区"
          title="返回教师工作区"
        >
          <NavigationIcon name="back" />
        </Link>
        <h1>课程维护</h1>
        <p className="lead">查看课程审核要求修改的维护待办，接手并跟进处理。</p>
      </header>
      <MaintenanceQueueView
        heading="维护待办"
        tabs={teacherMaintenanceTabs}
        activeTab={activeTab}
        onTabChange={(id) => {
          setActiveTab(id);
          setPage(1);
        }}
        items={list.data?.items ?? []}
        total={list.data?.total ?? 0}
        page={list.data?.page ?? page}
        size={list.data?.size ?? pageSize}
        loading={list.isPending}
        errorMessage={
          list.isError
            ? maintenanceErrorMessage(list.error, "维护待办加载失败，请重试。")
            : undefined
        }
        onRetry={() => void list.refetch()}
        refreshing={list.isFetching && !list.isPending}
        onRefresh={() => void list.refetch()}
        onOpen={(item) =>
          void navigate({ to: "/teacher/maintenance/$itemId", params: { itemId: item.itemId } })
        }
        onPageChange={setPage}
      />
    </section>
  );
}
