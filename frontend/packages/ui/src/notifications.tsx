import { Toaster } from "sonner";

export { toast } from "sonner";

export function NotificationHost() {
  return (
    <Toaster
      position="top-center"
      duration={3000}
      richColors
      closeButton
      containerAriaLabel="通知"
      toastOptions={{ closeButtonAriaLabel: "关闭通知" }}
    />
  );
}
