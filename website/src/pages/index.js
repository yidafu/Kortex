import React from 'react';
import Link from '@docusaurus/Link';
import useDocusaurusContext from '@docusaurus/useDocusaurusContext';
import Layout from '@theme/Layout';
import styles from './index.module.css';

// 首页项目背景：口径唯一来源 = 仓库根 AGENTS.md（项目定位/运行规模假设/技术栈）+ docs/rewrite-plan.md（收益论证/M1–M8）。
// 纪律：此页只做摘要导流，数字与裁定表述改动须先改权威文档再同步此处；不逐篇链接域文档（避免 onBrokenLinks 门禁面扩大），入口统一 /docs/design。

const stats = [
  { value: '12', label: '域核心设计（架构读序）' },
  { value: '11', label: '篇域测试用例' },
  { value: 'M1–M8', label: '全域排期执行序' },
  { value: '全绿', label: '前后端双链门禁' },
];

const CompassIcon = () => (
  <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
    <circle cx="12" cy="12" r="10" />
    <polygon points="16.24 7.76 14.12 14.12 7.76 16.24 9.88 9.88 16.24 7.76" />
  </svg>
);

const TrendIcon = () => (
  <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
    <polyline points="22 7 13.5 15.5 8.5 10.5 2 17" />
    <polyline points="16 7 22 7 22 13" />
  </svg>
);

const UsersIcon = () => (
  <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
    <path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" />
    <circle cx="9" cy="7" r="4" />
    <path d="M22 21v-2a4 4 0 0 0-3-3.87" />
    <path d="M16 3.13a4 4 0 0 1 0 7.75" />
  </svg>
);

const backgroundCards = [
  {
    icon: <CompassIcon />,
    title: '定位与由来',
    body: (
      <>
        Kortex2 是对既有 Kortex 中<strong>表单系统</strong>的全栈重新实现（后端 + 前端，技术栈沿用原选型并按裁定上抬）。
        原仓 2026-11-05 起废弃，冻结为<strong>行为基线 + 文档存档</strong>；Kortex2
        为表单域<strong>唯一存续实现，无回退目标</strong>——落地验证从「值得做」升级为「必须做」。
      </>
    ),
  },
  {
    icon: <TrendIcon />,
    title: '为什么重写',
    body: (
      <>
        收益论证结论（2026-11-05）：范围收敛 ~92%（取材面 ~3.4 万行 / 原仓 40.6 万行），
        另有<strong>栈上抬</strong>与<strong>序列化换血</strong>（Jackson → kotlinx.serialization）两条「增量代价≈重写」项，
        结构改良一次兑现。只重实现表单子系统及其直接依赖面，不复制整个平台。
      </>
    ),
  },
  {
    icon: <UsersIcon />,
    title: '运行规模（容量设计输入）',
    body: (
      <>
        集团 1 万人；承载内部全部工单业务，种类 30+（巡检 / 告警 / 热线 / 现场处置为代表）；
        活跃工单用户约 1,000；接入渠道多源（电话 / APP / 系统 API / IoT 告警 / 热线推送 / 轮询拉取），
        创建面幂等必选。结论：<strong>单 PG 单库 + 模块化单体</strong>充裕，分库分表 / 多租户不做。
      </>
    ),
  },
];

const domainGroups = [
  { name: '主链', color: '#6366f1', items: ['表单域', '表单设计器', '流程域', '工单工作台读面'] },
  { name: '主链支撑', color: '#0891b2', items: ['分派域', 'SLA域'] },
  { name: '主数据', color: '#059669', items: ['人员组织域', '排班值班域'] },
  { name: '横切', color: '#d97706', items: ['消息通知域', '统计报表域', '审计域', '接入集成域'] },
];

const techStacks = [
  {
    title: '后端',
    items: ['Kotlin 2.4.10', 'JDK 25 · 虚拟线程', 'Spring Boot 4.1', 'Exposed 1.6.1 + Migrations', 'PostgreSQL 19', 'kotlinx.serialization', 'detekt 硬门禁'],
  },
  {
    title: '前端',
    items: ['React 19 · Compiler 启用', 'TypeScript 7', 'Vite 8（rolldown/oxc）', 'StyleX + Radix', 'TanStack Query/Router/Form/Table', '产物级冒烟门禁'],
  },
];

const statusCards = [
  {
    no: '01',
    title: '脚手架',
    body: '前后端空仓基线已落地（不携带域实现与真实契约内容），双链门禁全绿。',
  },
  {
    no: '02',
    title: '设计',
    body: '12 篇域设计已至落码评审粒度；关键裁定已生效（表单域 R1–R11 / 流程域 FL0–FL9 / R6 表结构先行 / R11 工单状态机执行器）。',
  },
  {
    no: '03',
    title: '排期',
    body: 'M1–M8 全域排期已定（2026-11-07 依赖图重排，批次 ID 不重命名）；域落码随实施里程碑启动。',
  },
];

function Section({title, desc, children}) {
  return (
    <section className={styles.section}>
      <div className="container">
        <div className={styles.sectionHeader}>
          <h2 className={styles.sectionTitle}>{title}</h2>
          {desc && <p className={styles.sectionDesc}>{desc}</p>}
        </div>
        {children}
      </div>
    </section>
  );
}

export default function Home() {
  const {siteConfig} = useDocusaurusContext();
  return (
    <Layout title="首页" description={siteConfig.tagline}>
      <header className={styles.hero}>
        <div className="container">
          <div className={styles.heroInner}>
            <span className={styles.badge}>当前阶段＝设计阶段 · 已至落码评审粒度</span>
            <h1 className={styles.title}>
              {siteConfig.title.split('设计文档')[0]}
              <span className={styles.titleAccent}>设计文档</span>
            </h1>
            <p className={styles.tagline}>{siteConfig.tagline}</p>
            <div className={styles.ctaRow}>
              <Link className={`button button--lg ${styles.btnSolid}`} to="/docs/design">
                进入设计文档
              </Link>
              <Link className={`button button--lg ${styles.btnGhost}`} to="/docs/rewrite-plan">
                查看重写计划
              </Link>
            </div>
            <div className={styles.stats}>
              {stats.map((s) => (
                <div key={s.label} className={styles.stat}>
                  <div className={styles.statValue}>{s.value}</div>
                  <div className={styles.statLabel}>{s.label}</div>
                </div>
              ))}
            </div>
          </div>
        </div>
      </header>

      <main>
        <Section title="项目背景">
          <div className={`container ${styles.grid}`}>
            {backgroundCards.map((c) => (
              <div key={c.title} className={styles.card}>
                <div className={styles.iconWrap}>{c.icon}</div>
                <h3 className={styles.cardTitle}>{c.title}</h3>
                <p className={styles.cardBody}>{c.body}</p>
              </div>
            ))}
          </div>
        </Section>

        <Section
          title="域版图"
          desc="12 域设计 + 配套测试用例，按架构读序展开；总览入口见设计文档。">
          <div className={`container ${styles.grid} ${styles.gridFour}`}>
            {domainGroups.map((g) => (
              <div key={g.name} className={styles.card}>
                <div className={styles.groupHead}>
                  <span className={styles.dot} style={{background: g.color}} />
                  <span className={styles.groupName}>{g.name}</span>
                  <span className={styles.count}>{g.items.length} 域</span>
                </div>
                <div className={styles.chips}>
                  {g.items.map((item) => (
                    <span key={item} className={styles.chip}>
                      {item}
                    </span>
                  ))}
                </div>
              </div>
            ))}
          </div>
        </Section>

        <Section title="技术栈" desc="基线沿用原 Kortex 选型，偏离处以裁定注明（栈上抬 + 序列化换血）。">
          <div className={`container ${styles.grid} ${styles.gridTwo}`}>
            {techStacks.map((t) => (
              <div key={t.title} className={styles.card}>
                <h3 className={styles.cardTitle}>{t.title}</h3>
                <div className={`${styles.chips} ${styles.stackChips}`}>
                  {t.items.map((item) => (
                    <span key={item} className={styles.chip}>
                      {item}
                    </span>
                  ))}
                </div>
              </div>
            ))}
          </div>
          <div className={`container ${styles.contractLine}`}>
            契约 <strong>spec-first OpenAPI</strong>：openapi/ 为前后端唯一接口来源，破坏性变更走 oasdiff 门禁。
          </div>
        </Section>

        <Section title="当前状态">
          <div className={`container ${styles.grid}`}>
            {statusCards.map((c) => (
              <div key={c.no} className={styles.card}>
                <div className={styles.stepNo}>{c.no}</div>
                <h3 className={styles.cardTitle}>{c.title}</h3>
                <p className={styles.cardBody}>{c.body}</p>
              </div>
            ))}
          </div>
        </Section>

        <div className="container">
          <div className={styles.ctaBand}>
            <div className={styles.ctaBandTitle}>12 域设计已展开至落码评审粒度</div>
            <p className={styles.ctaBandDesc}>
              包结构规范居首、错误码占用表居末，测试用例与核心设计镜像同序；执行序以 docs/rewrite-plan.md §4.7 为准。
            </p>
            <Link className={`button button--lg ${styles.btnSolid}`} to="/docs/design">
              从设计文档总览进入
            </Link>
          </div>
        </div>
      </main>
    </Layout>
  );
}
