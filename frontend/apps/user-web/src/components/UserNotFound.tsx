import { NavigationIcon } from "@project2/ui/shell";
import { NotFoundPage } from "@project2/ui/not-found-page";
import { Link } from "@tanstack/react-router";

export function UserNotFound() {
  return (
    <NotFoundPage>
      <Link to="/" className="navigation-icon-link not-found-link" aria-label="返回" title="返回">
        <NavigationIcon name="back" />
      </Link>
    </NotFoundPage>
  );
}
