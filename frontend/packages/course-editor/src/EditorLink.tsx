import {
  createContext,
  useContext,
  type ComponentType,
  type ComponentPropsWithoutRef,
} from "react";
import type { DraftTab } from "./tabs";

export type EditorLinkProps = Pick<
  ComponentPropsWithoutRef<"a">,
  "className" | "children" | "aria-label" | "title" | "aria-current" | "onClick"
> & {
  route:
    | { destination: "list" }
    | { destination: "settings"; courseId: string; tab?: DraftTab }
    | { destination: "sections"; courseId: string; sectionId?: string };
};

const Navigation = createContext<ComponentType<EditorLinkProps> | null>(null);
export const EditorNavigation = Navigation.Provider;

export function EditorLink(props: EditorLinkProps) {
  const Link = useContext(Navigation);
  if (!Link) throw new Error("Course editor navigation is missing.");
  return <Link {...props} />;
}
