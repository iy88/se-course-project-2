import { QaComposer, type QaComposerProps } from "./QaComposer";

export function QaComposerSlot({
  archived,
  composerProps,
}: {
  archived: boolean;
  composerProps: QaComposerProps;
}) {
  if (archived) return null;
  return (
    <div className="qa-composer-area">
      <QaComposer {...composerProps} />
    </div>
  );
}
