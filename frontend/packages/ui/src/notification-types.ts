export type NotificationInboxItem = {
  notificationId: string;
  subjectType: string;
  subjectId: string;
  eventType: string;
  transferId?: string;
  summary: string;
  createdAt: string;
  readAt: string | null;
};

export type NotificationPageQuery = {
  page: number;
  size: number;
  unreadOnly: boolean;
};

export type NotificationPageData = {
  items: readonly NotificationInboxItem[];
  total: number;
  page: number;
  size: number;
};

export type NotificationListState = {
  data?: NotificationPageData;
  isPending: boolean;
  isFetching: boolean;
  isError: boolean;
  error: unknown;
  refetch: () => unknown;
};

export type NotificationInboxProps = {
  items: readonly NotificationInboxItem[];
  total: number;
  page: number;
  size: number;
  unreadOnly: boolean;
  onUnreadOnlyChange: (unreadOnly: boolean) => void;
  onRefresh: () => void;
  refreshing?: boolean;
  onPageChange: (page: number) => void;
  loading?: boolean;
  errorMessage?: string;
  onRetry?: () => void;
  sourceTypeLabelOf: (subjectType: string) => string;
  sourceLabelOf: (notification: NotificationInboxItem) => string | undefined;
  onOpenSource: (notification: NotificationInboxItem) => void;
  onBatchRead: (notifications: readonly NotificationInboxItem[]) => Promise<string[]>;
  sourceMarkError?: string;
  onRetrySourceMark: () => void;
};
