import { Link, Navigate } from "@tanstack/react-router";
import { Discovery } from "../components/Discovery";
import { canUse } from "../identity";
import { sessionIdentity, useSessionState } from "../session";

const questions = [
  ["不登录能看什么？", "可以浏览公开首页。进入学习空间或受保护的页面需要登录。"],
  ["登录后去哪里？", "有权访问时，会回到你原来打开的页面。直接登录会进入学习空间。"],
  ["怎么查看教师审核状态？", "登录后打开右上角账号菜单，再选择「查看审核状态」。"],
] as const;

function HomeHero({ pending }: { pending: boolean }) {
  return (
    <section className="landing-hero">
      <div className="site-width hero-inner">
        <div className="hero-copy">
          <h1>选一门课，开始学</h1>
          <p>按课程找讲义和课件。遇到不懂的地方，也可以直接问。</p>
          <Link to="/" hash="discover" className="button hero-action">
            浏览课程
          </Link>
          {pending ? (
            <Link to="/pending" className="hero-secondary">
              查看审核状态
            </Link>
          ) : (
            <Link to="/login" search={{}} className="hero-secondary">
              登录
            </Link>
          )}
        </div>
        <div className="hero-photo" aria-hidden="true" />
      </div>
    </section>
  );
}

function LandingFeatures() {
  return (
    <>
      <section id="questions" className="landing-feature">
        <div>
          <p className="feature-kicker">课程问答</p>
          <h2>看不懂的地方，直接问</h2>
          <p>课笺会标出参考章节，你可以点开看原文。</p>
        </div>
        <div className="feature-example" aria-hidden="true">
          <span>问</span>
          <strong>什么是广度优先搜索？</strong>
          <small>参考：数据结构 · 第 3 章</small>
        </div>
      </section>
      <section className="landing-feature feature-reverse">
        <div>
          <p className="feature-kicker">学习进度</p>
          <h2>上次学到哪，这次接着学</h2>
          <p>不用翻找，打开课程就能回到上次的位置。</p>
        </div>
        <div className="feature-example" aria-hidden="true">
          <span>学习目录</span>
          <strong>图的遍历</strong>
          <small>第 3 章 · 上次学习的位置</small>
        </div>
      </section>
    </>
  );
}

export function HomePage() {
  const identity = sessionIdentity(useSessionState());
  if (identity && canUse(identity, "student")) {
    return <Navigate to="/dashboard" replace />;
  }

  return (
    <>
      <HomeHero pending={identity?.accessLevel === "PENDING_TEACHER"} />
      <div className="site-width landing-body">
        <Discovery />
        <LandingFeatures />
        <section id="faq" className="landing-faq" aria-labelledby="faq-title">
          <h2 id="faq-title">常见问题</h2>
          {questions.map(([question, answer]) => (
            <details key={question}>
              <summary>{question}</summary>
              <p>{answer}</p>
            </details>
          ))}
        </section>
      </div>
    </>
  );
}
