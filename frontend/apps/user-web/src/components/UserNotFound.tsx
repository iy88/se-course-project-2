import { NotFoundPage } from "@project2/ui/not-found-page";
import { Link } from "@tanstack/react-router";

export function UserNotFound() {
  return (
    <NotFoundPage>
      <Link to="/" className="not-found-link">
        返回
      </Link>
    </NotFoundPage>
  );
}
