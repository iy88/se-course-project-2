import { maintenanceErrorMessage } from "@project2/api-client/maintenance";
import { MaintenanceQueueView } from "@project2/ui/maintenance-queue";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import {
  adminMaintenanceTabs,
  useMaintenanceIdentity,
  useMaintenanceList,
} from "../features/course-maintenance/hooks";

const pageSize = 20;

export function MaintenanceQueuePage() {
  const navigate = useNavigate();
  const identity = useMaintenanceIdentity();
  const [activeTab, setActiveTab] = useState("fallback");
  const [page, setPage] = useState(1);
  const tab =
    adminMaintenanceTabs.find((entry) => entry.id === activeTab) ?? adminMaintenanceTabs[0];
  const list = useMaintenanceList(identity, {
    status: tab.status,
    ...(tab.disposition ? { disposition: tab.disposition } : {}),
    page,
    size: pageSize,
  });

  return (
    <div className="page-stack">
      <MaintenanceQueueView
        heading="课程维护待办"
        tabs={adminMaintenanceTabs}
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
          void navigate({ to: "/maintenance/$itemId", params: { itemId: item.itemId } })
        }
        onPageChange={setPage}
      />
    </div>
  );
}
