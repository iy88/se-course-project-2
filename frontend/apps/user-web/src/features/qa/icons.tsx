import type { PropsWithChildren, ReactNode } from "react";
import type { AttachmentKind } from "./qa-component-utils";

function Icon({ size = 16, children }: PropsWithChildren<{ size?: number }>) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={1.7}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      focusable="false"
    >
      {children}
    </svg>
  );
}

export function CopyIcon() {
  return (
    <Icon>
      <rect x="9" y="9" width="10" height="10" rx="2" />
      <path d="M5 15V6a2 2 0 0 1 2-2h9" />
    </Icon>
  );
}

export function QueryRewriteIcon() {
  return (
    <Icon size={20}>
      <path d="M12 3.4A7.5 7.5 0 1 0 17 11M14.8 15.8 21 22" />
      <path d="m9 11 .6-3 6.4-6.4A1.7 1.7 0 0 1 18.4 4L12 10.4 9 11Z" />
    </Icon>
  );
}

export function RefreshIcon() {
  return (
    <Icon>
      <path d="M20 11a8 8 0 0 0-14.9-3" />
      <path d="M4 4v4h4" />
      <path d="M4 13a8 8 0 0 0 14.9 3" />
      <path d="M20 20v-4h-4" />
    </Icon>
  );
}

export function FeedbackIcon() {
  return (
    <Icon>
      <path d="M20 15a2 2 0 0 1-2 2H8l-4 3V6a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2z" />
    </Icon>
  );
}

export function EditIcon() {
  return (
    <Icon>
      <path d="M12 20h9" />
      <path d="M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4z" />
    </Icon>
  );
}

export function TrashIcon() {
  return (
    <Icon>
      <path d="M3 6h18" />
      <path d="M8 6V4h8v2" />
      <path d="M6 6l1 14h10l1-14" />
    </Icon>
  );
}

export function ChevronLeftIcon() {
  return (
    <Icon size={14}>
      <path d="M15 6l-6 6 6 6" />
    </Icon>
  );
}

export function ChevronRightIcon() {
  return (
    <Icon size={14}>
      <path d="M9 6l6 6-6 6" />
    </Icon>
  );
}

export function ArrowDownIcon() {
  return (
    <Icon size={14}>
      <path d="M12 5v14" />
      <path d="M6 13l6 6 6-6" />
    </Icon>
  );
}

export function PlusIcon() {
  return (
    <Icon size={15}>
      <path d="M12 5v14" />
      <path d="M5 12h14" />
    </Icon>
  );
}

export function CloseIcon() {
  return (
    <Icon size={15}>
      <path d="M6 6l12 12" />
      <path d="M18 6L6 18" />
    </Icon>
  );
}

export function PanelLeftIcon() {
  return (
    <Icon>
      <rect x="3" y="4" width="18" height="16" rx="2" />
      <path d="M9 4v16" />
    </Icon>
  );
}

export function SendIcon() {
  return (
    <Icon size={17}>
      <path d="M12 19V5" />
      <path d="M6 11l6-6 6 6" />
    </Icon>
  );
}

export function EyeIcon() {
  return (
    <Icon>
      <path d="M2 12s3.6-6 10-6 10 6 10 6-3.6 6-10 6S2 12 2 12z" />
      <circle cx="12" cy="12" r="2.5" />
    </Icon>
  );
}

export function InfoIcon() {
  return (
    <Icon size={14}>
      <circle cx="12" cy="12" r="9" />
      <path d="M12 11v5" />
      <path d="M12 8h.01" />
    </Icon>
  );
}

export function PaperclipIcon() {
  return (
    <Icon size={17}>
      <path d="M20 11l-8.5 8.5a5 5 0 0 1-7-7L13 4a3.5 3.5 0 0 1 5 5l-8.5 8.5a2 2 0 0 1-3-3L14 7" />
    </Icon>
  );
}

const fileMarks: Record<AttachmentKind, ReactNode> = {
  pdf: (
    <path
      strokeWidth="1.25"
      d="M11.3 12.2C8.4 5.3 14.3 4.8 12 11.6C10.3 16.7 6.6 20.4 6 18.2C5.4 16 13.5 13 17 14.3C20.6 15.8 15.5 18.1 11.3 12.2Z"
    />
  ),
  word: <path strokeWidth="2" d="m6.8 10 2.3 8 2.9-6.3 2.9 6.3 2.3-8" />,
  slides: (
    <path
      fill="white"
      stroke="none"
      d="M11.4 9v5.6H17A5 5 0 1 1 11.4 9Zm1.3-.8a5.2 5.2 0 0 1 5.2 5.2h-5.2Z"
    />
  ),
  sheet: <path strokeWidth="2.3" d="m8.7 10 6.6 8m0-8-6.6 8" />,
  csv: <path strokeWidth="1.3" d="M7 10h10v8H7zM7 14h10m-6-4v8" />,
  markdown: <path d="M6.5 17v-6.5l2.8 3.8 2.8-3.8V17m4-6.5V17m-2-2 2 2 2-2" />,
  text: <path d="M8 10h8m-8 4h8m-8 4h5" />,
  image: (
    <>
      <circle cx="9" cy="10.5" r="1.5" fill="white" stroke="none" />
      <path d="m6.5 17 3-3 2 2 3.5-4 2.5 3" />
    </>
  ),
  file: null,
};

export function AttachmentIcon({ kind }: { kind: AttachmentKind }) {
  return (
    <svg width="25" height="25" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
      <path d="M3 3.5A2.5 2.5 0 0 1 5.5 1H14l7 7v12.5a2.5 2.5 0 0 1-2.5 2.5h-13A2.5 2.5 0 0 1 3 20.5Z" />
      <path fill="white" opacity=".45" d="M14 1v5a2 2 0 0 0 2 2h5Z" />
      <g fill="none" stroke="white" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round">
        {fileMarks[kind]}
      </g>
    </svg>
  );
}
