import { Link, Navigate } from "@tanstack/react-router";
import courseQa from "../assets/landing-course-qa.webp";
import studyProgress from "../assets/landing-study-progress.webp";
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
      <div>
        <p className="feature-kicker">课程问答 · 功能预览</p>
        <Heading>看不懂的地方，直接问</Heading>
        <p>回答会附上相关章节，方便回看原文。</p>
        <p>
          <a href="/qa" className="button button-primary">
            进入问答工作区
          </a>
        </p>
      </div>
      <img
        className="feature-example"
        src={courseQa}
        alt="课程问答示意：广度优先搜索从起点出发，按层访问节点，回答引用《数据结构》第 3 章。"
        width={1080}
        height={720}
        loading="lazy"
      />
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
        <div>
          <p className="feature-kicker">学习进度 · 功能预览</p>
          <h2>上次学到哪，这次接着学</h2>
          <p>不用翻找，打开课程就能回到上次的位置。</p>
        </div>
        <img
          className="feature-example"
          src={studyProgress}
          alt="学习进度示意：《数据结构》目录标出上次学习的位置，可从第 3 章「图的遍历」继续。"
          width={1080}
          height={720}
          loading="lazy"
        />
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
