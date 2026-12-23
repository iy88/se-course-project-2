import { NavigationIcon } from "@project2/ui/shell";
import { Link, Navigate } from "@tanstack/react-router";
import { Discovery } from "../components/Discovery";
import { canEnter } from "../identity";
import { sessionIdentity, useSessionState } from "../session";

const questions = [
  ["不登录能看什么？", "可以浏览公开首页。进入学习空间或受保护的页面需要登录。"],
  ["登录后去哪里？", "有权访问时，会回到你原来打开的页面。直接登录会进入学习空间。"],
  ["怎么查看教师审核状态？", "登录后打开右上角账号菜单，进入「账号设置」查看教师资格。"],
] as const;

function HomeHero() {
  return (
    <section className="landing-hero">
      <div className="site-width hero-inner">
        <div className="hero-copy">
          <h1>选一门课，开始学</h1>
          <p>从课程目录开始，按学科浏览课程。</p>
          <Link to="/courses" search={{}} className="button hero-action">
            浏览课程
          </Link>
        </div>
        <div className="hero-photo" aria-hidden="true" />
      </div>
    </section>
  );
}

function CourseQuestionsPreview({ standalone = false }: { standalone?: boolean }) {
  const Heading = standalone ? "h1" : "h2";
  return (
    <section id="questions" className="landing-feature">
      <div className="feature-copy">
        <p className="feature-kicker">课程问答</p>
        <Heading>边读边问，查看答案出处</Heading>
        <p>点击小节标题旁的问号图标提问。如果回答引用了课程资料，点开引用就能核对原文。</p>
        <Link to="/qa" className="button">
          进入课程问答
          <NavigationIcon name="forward" />
        </Link>
      </div>
      <figure className="feature-example">
        <figcaption>
          <NavigationIcon name="feedback" />
          问答示例
        </figcaption>
        <p className="example-question">下午两点，广场比林下热多少？</p>
        <div className="example-answer">
          <p>
            广场比林下高 <strong>4.8&nbsp;℃</strong>。
          </p>
          <p>广场气温为 36.4&nbsp;℃，林下为 31.6&nbsp;℃。</p>
          <p className="example-source">
            <NavigationIcon name="material" />
            <span>《同一时刻，哪里更热？》第&nbsp;1&nbsp;页</span>
          </p>
        </div>
      </figure>
    </section>
  );
}

export function QuestionsPage() {
  return (
    <div className="site-width landing-body">
      <CourseQuestionsPreview standalone />
    </div>
  );
}

function LandingFeatures() {
  return (
    <>
      <CourseQuestionsPreview />
      <section className="landing-feature feature-reverse">
        <div className="feature-copy">
          <p className="feature-kicker">学习空间</p>
          <h2>回到上次读过的小节</h2>
          <p>从「继续学习」打开上次读过的小节，或在「最近浏览」里找回看过的图表和讲义。</p>
          <Link to="/dashboard" className="button button-secondary">
            进入学习空间
            <NavigationIcon name="forward" />
          </Link>
        </div>
        <figure className="feature-example">
          <figcaption>
            <NavigationIcon name="course" />
            学习记录示例
          </figcaption>
          <div className="example-record">
            <div className="example-course">
              <strong>城市热岛调查：从校园出发</strong>
              <span>已浏览 3 / 4 节</span>
            </div>
            <progress value={3} max={4} aria-label="示例课程已浏览节数" />
            <dl>
              <dt>
                <NavigationIcon name="chapter" />
                上次读到
              </dt>
              <dd>从六次配对读数画出温差曲线</dd>
              <dt>
                <NavigationIcon name="material" />
                最近浏览
              </dt>
              <dd>六个时刻的气温变化</dd>
            </dl>
          </div>
        </figure>
      </section>
    </>
  );
}

export function HomePage() {
  const identity = sessionIdentity(useSessionState());
  if (identity && canEnter(identity, "/dashboard")) {
    return <Navigate to="/dashboard" replace />;
  }

  return (
    <>
      <HomeHero />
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
