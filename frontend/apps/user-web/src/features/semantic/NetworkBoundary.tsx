import { Component, type ReactNode } from "react";

type Props = { children: ReactNode; label: string; className: string };

/** Remount the lazy owner on retry: React caches a rejected import on the lazy component. */
export class NetworkBoundary extends Component<Props> {
  state = { failed: false };

  static getDerivedStateFromError() {
    return { failed: true };
  }

  render() {
    if (!this.state.failed) return this.props.children;
    return (
      <div role="alert" className={this.props.className}>
        <p>暂时无法显示{this.props.label}。</p>
        <button
          type="button"
          className="button button-secondary"
          onClick={() => this.setState({ failed: false })}
        >
          重试加载{this.props.label}
        </button>
      </div>
    );
  }
}
