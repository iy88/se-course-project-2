/** The material feedback target accepted by the shared feedback form owned by the feedback slice. */
export type MaterialFeedbackTarget = {
  targetType: "material";
  targetId: string;
  type: "material_content";
};

/**
 * Entry point for reporting a material version. The host renders the shared feedback composer and
 * passes the fixed target; this component never uploads or modifies material content itself.
 */
export function MaterialFeedbackEntry({
  materialVersionId,
  onOpen,
  label = "纠错",
}: {
  materialVersionId: string;
  onOpen: (target: MaterialFeedbackTarget) => void;
  label?: string;
}) {
  return (
    <button
      type="button"
      className="link-button"
      onClick={() =>
        onOpen({ targetType: "material", targetId: materialVersionId, type: "material_content" })
      }
    >
      {label}
    </button>
  );
}
