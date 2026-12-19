import { PRODUCT_VERSION, usePWA } from './pwa';
import { localRead, localWrite } from './storage';
import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { ArrowRight, ArrowUp, ArrowUpRight, ChartNoAxesColumn, TrendingUp, Trophy, ChevronDown, Code2 as Github, Download, ExternalLink, Grid2X2, Heart, Image, Menu, Monitor, Moon, Sun, Radio, RefreshCw, Smartphone, Sparkles, X } from 'lucide-react';
import { supportUrl } from './sponsors';
import { androidRelease, siteAnnouncements, type SiteAnnouncement } from './site';
import { useSiteMotion } from './site-motion';
import { ProductPreview, ScoreOrbit } from './SiteVisuals';
import { IOSInstallSteps } from './IOSInstallGuide';
import { isIOSDevice } from './ios-install';
import './landing.css';
import { Check, Copy, Users, CloudDownload } from 'lucide-react';

const groupCard = new URL('./psq-qq-group.jpg', import.meta.url).href;
function CopyValue({ value, label }: { value: string; label: string }) {
  const [status, setStatus] = useState('');
  useEffect(() => {
    if (!status) return;
    const timer = setTimeout(() => setStatus(''), 2400);
    return () => clearTimeout(timer);
  }, [status]);
  return <button className="site-inline-link option-copy" onClick={async () => {
    try { await navigator.clipboard.writeText(value); setStatus('已复制'); }
    catch { setStatus('请手动复制'); }
  }}>{status === '已复制' ? <Check size={16} /> : <Copy size={16} />}<span aria-live="polite">{status || label}</span></button>;
}

function DownloadOptions() {
  return <div className="download-options">
    <section>
      <h3><Users size={20} />加入 QQ 群</h3>
      <div className="option-value"><span>群号 <b>1138504500</b></span><CopyValue value="1138504500" label="复制群号" /></div>
      <a className="group-code" href={groupCard} target="_blank" rel="noopener noreferrer" aria-label="查看 QQ 群二维码原图">
        <img src={groupCard} alt="Phi Score Query #2 加群二维码" />
      </a>
    </section>
    <section>
      <h3><CloudDownload size={21} />蓝奏云下载</h3>
      <div className="option-value"><span>下载密码 <b>ggfy</b></span><CopyValue value="ggfy" label="复制密码" /></div>
      <a className="site-button site-button-blue" href="https://wwbur.lanzoup.com/ibdOL4k7zs6b" target="_blank" rel="noopener noreferrer">前往蓝奏云下载 APK<ExternalLink size={16} /></a>
    </section>
  </div>;
}

const repository = 'https://github.com/SanGeDian123/Phi-Score-Query';
const appUrl = '/app/';
const features = [
  { page: 'scores', icon: ChartNoAxesColumn, title: '最佳成绩', detail: 'B30 · P30 · Best N' },
  { page: 'rks-trend', icon: TrendingUp, title: 'RKS 趋势', detail: '追踪每一次进步' },
  { page: 'song', icon: Grid2X2, title: '谱面定数', detail: '查询单曲与难度' },
  { page: 'image', icon: Image, title: '成绩图生成', detail: '多种样式一键分享' },
  { page: 'leaderboard', icon: Trophy, title: '排行榜', detail: '查看玩家排名' },
  { page: 'more', icon: Sparkles, title: '更多玩法', detail: '签到与 RKS 猜猜乐' },
];
const sections = [
  { id: 'features', label: '功能' }, { id: 'preview', label: '预览' },
  { id: 'news', label: '公告' }, { id: 'faq', label: '常见问题' },
];

type DialogState = { type: 'downloads' } | { type: 'install' } | { type: 'privacy' } | { type: 'release' } | { type: 'announcements' } | { type: 'announcement'; item: SiteAnnouncement } | null;
function SiteDialog({ title, children, close }: { title: string; children: ReactNode; close: () => void }) {
  const ref = useRef<HTMLDialogElement>(null), titleId = useId();
  useEffect(() => {
    const dialog = ref.current!, previous = document.body.style.overflow;
    dialog.showModal(); document.body.style.overflow = 'hidden';
    return () => { dialog.close(); document.body.style.overflow = previous; };
  }, []);
  useEffect(() => { ref.current?.querySelector<HTMLButtonElement>('button')?.focus(); }, [title]);
  return <dialog ref={ref} className="site-dialog" aria-labelledby={titleId}
    onCancel={event => { event.preventDefault(); close(); }}
    onClick={event => { if (event.target === event.currentTarget) close(); }}>
    <section className="site-dialog-content">
      <header><h2 id={titleId}>{title}</h2><button className="site-icon-button" aria-label="关闭弹窗" onClick={close}><X size={22} /></button></header>
      {children}
    </section>
  </dialog>;
}

const dateLabel = (value: string) => value.slice(0, 10).replaceAll('-', '.');
function usePublicFeed<T>(url: string, parse: (value: unknown) => T) {
  const [result, setResult] = useState<{ data?: T; loading: boolean; failed: boolean }>({ loading: true, failed: false });
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 15000);
    let active = true;
    async function load() {
      try {
        const response = await fetch(url, { signal: controller.signal, cache: 'no-store', credentials: 'omit' });
        if (!response.ok) throw new Error(String(response.status));
        const data = parse(await response.json());
        if (active) setResult({ data, loading: false, failed: false });
      } catch {
        if (active) setResult({ loading: false, failed: true });
      } finally {
        clearTimeout(timer);
      }
    }
    void load();
    return () => { active = false; clearTimeout(timer); controller.abort(); };
  }, [url, parse, attempt]);
  function retry() {
    setResult({ loading: true, failed: false });
    setAttempt(value => value + 1);
  }
  return { ...result, retry };
}

export default function LandingPage() {
  const rootRef = useRef<HTMLDivElement>(null);
  useSiteMotion(rootRef);
  const [menu, setMenu] = useState(false), [dialog, setDialog] = useState<DialogState>(null);
  const [dark, setDark] = useState(() => localRead('site-dark', localRead<{ dark?: boolean }>('preferences', {}).dark === true));
  function toggleTheme() {
    localWrite('site-dark', !dark);
    setDark(!dark);
  }
  useEffect(() => {
    document.querySelector('meta[name="color-scheme"]')?.setAttribute('content', dark ? 'dark' : 'light');
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', dark ? '#0b0c0f' : '#f3f4f6');
  }, [dark]);
  const menuToggle = useRef<HTMLButtonElement>(null);
  const { data: release, loading, retry: retryRelease } = usePublicFeed('/api/app-update', androidRelease);
  const { data: announcements = [], loading: newsLoading, failed: newsFailed, retry: retryNews } = usePublicFeed('/api/announcements', siteAnnouncements);
  const pwa = usePWA(true);
  useEffect(() => {
    document.title = 'Phi Score Query';
    const section = document.getElementById(location.hash.slice(1));
    if (section && rootRef.current?.contains(section)) section.scrollIntoView({ behavior: 'instant' });
  }, []);
  useEffect(() => {
    if (!menu) return;
    rootRef.current?.querySelector<HTMLAnchorElement>('#site-navigation a')?.focus({ preventScroll: true });
    const escape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') { setMenu(false); menuToggle.current?.focus(); }
    };
    const outside = (event: Event) => {
      if (event.target instanceof Element && !event.target.closest('.site-header')) setMenu(false);
    };
    document.addEventListener('keydown', escape);
    document.addEventListener('pointerdown', outside);
    document.addEventListener('focusin', outside);
    return () => {
      document.removeEventListener('keydown', escape);
      document.removeEventListener('pointerdown', outside);
      document.removeEventListener('focusin', outside);
    };
  }, [menu]);
  const close = () => setDialog(null);
  const newsCards = announcements.slice(0, 3);
  return <div className="psq-site" data-theme={dark ? 'dark' : 'light'} ref={rootRef}>
    <div className="site-flow" aria-hidden="true" />
    <a className="site-skip" href="#main">跳转到正文</a>
    <header className="site-header">
      <div className="site-container site-header-inner">
        <a href="/" className="site-brand" aria-label="PSQ 官网首页"><img src="/icons/icon-192.png" width="40" height="40" alt="" /><strong>Phi Score Query</strong></a>
        <nav id="site-navigation" className={'site-navigation' + (menu ? ' is-open' : '')} aria-label="官网导航">
          {sections.map(({ id, label }) => <a key={id} href={'#' + id} data-section-link={id} onClick={() => setMenu(false)}>{label}</a>)}
        </nav>
        <div className="header-tools">
          <button className="site-icon-button" aria-label={dark ? '切换至日间模式' : '切换至夜间模式'} onClick={toggleTheme}>
            {dark ? <Sun size={20} /> : <Moon size={20} />}
          </button>
          <a className="site-github site-icon-button" href={repository} target="_blank" rel="noopener noreferrer" aria-label="在 GitHub 查看源码"><Github size={19} /></a>
          <a className="header-app" href={appUrl}>进入网页版<ArrowUpRight size={16} /></a>
          <a className="site-button primary header-download" href="#download" data-section-link="download"
            aria-label="下载与安装" onClick={() => setMenu(false)}>
            <Download size={18} /><span>下载<span className="download-suffix">与安装</span></span>
          </a>
          <button ref={menuToggle} className="site-icon-button site-menu-toggle" aria-label={menu ? '收起导航' : '展开导航'} aria-expanded={menu} aria-controls="site-navigation" onClick={() => setMenu(!menu)}>{menu ? <X /> : <Menu />}</button>
        </div>
      </div>
    </header>
    {pwa.updateReady && <div className="site-update" role="status">官网与网页版有新版本可用<button onClick={pwa.applyUpdate}>立即更新<RefreshCw size={14} /></button></div>}
    <main id="main">
      <section id="features" className="site-hero" aria-labelledby="product-title">
        <div className="orbit-stage">
          <ScoreOrbit />
          <div className="hero-copy">
            <svg className="hero-equalizer" viewBox="0 0 96 48" aria-hidden="true">
              {[6, 14, 24, 16, 35, 46, 27, 15, 29, 20, 10, 5].map((height, i) =>
                <rect key={i} x={i * 8 + 1.5} y={(48 - height) / 2} width="5" height={height} rx="2.5" fill="currentColor" />)}
            </svg>
            <h1 id="product-title">Phi Score <span>Query</span></h1>
            <p className="hero-subtitle">多功能 Phigros 查分工具</p>
          </div>
          <div className="hero-actions">
            <a className="site-button primary" href={release?.apkUrl || '#download'} download={release ? true : undefined}
              onClick={!release && !loading ? retryRelease : undefined}><Download size={18} />下载 Android 版</a>
            <a className="site-button secondary" href={appUrl}><Monitor size={18} />打开网页版</a>
          </div>
          <nav className="orbit-features" aria-label="网页版功能快捷入口">
            {features.map(({ page, icon: Icon, title, detail }) =>
              <a key={page} href={appUrl + '#' + page} className="orbit-link">
                <span className="orbit-icon"><Icon size={23} strokeWidth={1.9} /></span>
                <span><strong>{title}</strong><small>{detail}</small></span>
              </a>)}
          </nav>
        </div>
        <a className="hero-explore" href="#download">查看安装方式<ChevronDown size={18} /></a>
      </section>

      <section id="download" className="download-section site-section" aria-labelledby="download-title">
        <div className="site-container">
          <h2 id="download-title">下载与安装</h2>
          <div className="download-pair">
            <article className="download-card site-android">
              <div className="android-heading">
                <h3><Smartphone size={26} />Android 客户端</h3>
                {release && <button className="site-inline-link" onClick={() => setDialog({ type: 'release' })}>更新内容<ArrowRight size={15} /></button>}
              </div>
              <p>支持查分、生成成绩图、谱面播放和分段练习。</p>
              <div className="release-meta" aria-live="polite">
                <strong>{release?.versionName || (loading ? '正在获取最新版本…' : '暂时无法获取下载地址')}</strong>
                <span>Android 8.0 及以上{release?.sizeBytes ? ' · ' + (release.sizeBytes / 1048576).toFixed(1) + ' MB' : ''}</span>
              </div>
              <div className="download-actions">
                {release ?
                  <a className="site-button primary" href={release.apkUrl} download><Download size={19} />立即下载 APK</a>
                : <button className="site-button primary" disabled={loading} onClick={retryRelease}>
                  <RefreshCw size={18} />{loading ? '正在获取下载地址…' : '重新获取下载地址'}
                </button>}
                <button className="site-inline-link more-downloads" aria-haspopup="dialog" onClick={() => setDialog({ type: 'downloads' })}>更多下载方式<ChevronDown size={16} /></button>
              </div>
            </article>
            <article className="download-card">
              <h3><Monitor size={26} />PSQ 网页版</h3>
              <p>用浏览器直接查分，也可以将 PSQ 添加到主屏幕。</p>
              <div className="release-meta"><strong>{PRODUCT_VERSION}</strong><span>iOS / iPadOS · Windows · macOS</span></div>
              <div className="download-actions">
                <a className="site-button secondary" href={appUrl}>打开网页版<ArrowUpRight size={18} /></a>
                <button className="site-inline-link" onClick={() => setDialog({ type: 'install' })}>安装说明<ArrowRight size={15} /></button>
              </div>
            </article>
          </div>
        </div>
      </section>

      <section id="preview" className="site-container site-section preview-section" aria-label="应用预览">
        <ProductPreview />
      </section>

      <div className="site-container info-layout">
        <section id="news" className="site-section">
          <div className="info-heading"><h2>最新公告</h2>{announcements.length > 3 && <button className="site-inline-link" onClick={() => setDialog({ type: 'announcements' })}>全部公告<ArrowRight size={15} /></button>}</div>
          <div className="site-news-grid" aria-live="polite" aria-busy={newsLoading}>
            {newsLoading ? <p className="site-news-empty">正在加载公告…</p> : newsCards.length ? newsCards.map(item =>
              <button key={item.id} className="site-news-card" onClick={() => setDialog({ type: 'announcement', item })}>
                <time dateTime={item.publishedAt.slice(0, 10)}>{dateLabel(item.publishedAt)}</time>
                <strong>{item.title}</strong><ArrowUpRight size={18} /><span>{item.body}</span>
              </button>) : <div className="site-news-empty">
                <Radio size={26} aria-hidden="true" />
                <p>{newsFailed ? '暂时无法加载公告。' : '暂无公告。'}</p>
                {newsFailed && <button className="site-inline-link" onClick={retryNews}><RefreshCw size={15} />重新加载</button>}
              </div>}
          </div>
        </section>
      <section className="site-section site-faq-section" id="faq"><div className="site-faq-heading"><h2>常见问题</h2><a className="site-inline-link" href={repository} target="_blank" rel="noopener noreferrer">了解开源项目<ExternalLink size={15} /></a></div><div className="site-faq-list"><details><summary>PSQ 是什么？<ChevronDown size={19} /></summary><p>Phi Score Query（PSQ）是一个由玩家开发的 Phigros 成绩查询工具，提供成绩列表、定数查询、成绩图生成、RKS 计算与互动功能。本项目为非官方玩家项目，与南京鸽游网络有限公司及《Phigros》官方不存在授权、合作或运营关系。</p></details><details><summary>iPhone 上怎么使用？<ChevronDown size={19} /></summary><p>使用 Safari 打开 PSQ 网页版，通过 TapTap 扫码或 SessionToken 登录。你也可以从 Safari 的分享菜单选择“添加到主屏幕”，以后直接从桌面打开。</p><button className="site-inline-link" onClick={() => setDialog({ type: 'install' })}>查看详细步骤<ArrowRight size={14} /></button></details><details><summary>网页版和 Android 版有什么区别？<ChevronDown size={19} /></summary><p>两端共用 PSQ 后端，均支持成绩查询、成绩图、定数表、排行榜、签到和 RKS 猜猜乐。谱面播放、分段练习与谱面资源管理目前由 Android 版提供。</p></details><details><summary>登录时需要什么？<ChevronDown size={19} /></summary><p>支持大陆版 TapTap 扫码或输入 SessionToken。首次使用时，在登录页面选择合适的方式即可；网页与 Android 客户端分别保存各自的登录状态。</p></details><details><summary>离线时还能查看成绩吗？<ChevronDown size={19} /></summary><p>网页版首次联网使用并缓存后，可以离线查看已缓存的成绩。登录、获取最新成绩、签到、图片生成与互动功能需要网络连接。</p></details></div></section>
      </div>
      <section id="support" className="site-container site-support" aria-labelledby="support-title">
        <h2 id="support-title"><Heart size={19} strokeWidth={1.8} aria-hidden="true" />支持我们</h2>
        <p>你的赞助将用于 PSQ 的持续开发和服务器维护。</p>
        <a className="site-inline-link" href={supportUrl} target="_blank" rel="noopener noreferrer">
          前往爱发电<ArrowUpRight size={16} aria-hidden="true" />
        </a>
      </section>
    </main>
    <footer className="site-footer">
      <div className="site-container">
        <div className="footer-main"><a href="/" className="footer-brand" aria-label="PSQ 官网首页"><img src="/icons/icon-192.png" width="40" height="40" alt="" /><strong>Phi Score Query</strong></a>
          <div className="site-footer-links"><a href={repository} target="_blank" rel="noopener noreferrer">GitHub<ArrowUpRight size={14} /></a><a href={appUrl + '#feedback'}>反馈建议</a><button onClick={() => setDialog({ type: 'privacy' })}>隐私说明</button><a href="/licenses.txt" target="_blank" rel="noopener noreferrer">开源许可</a></div>
        </div>
        <div className="footer-bottom"><p>PSQ 为非官方玩家项目，与南京鸽游网络有限公司及《Phigros》官方不存在授权、合作或运营关系。<br />Phigros、TapTap 及相关游戏素材归各自权利人所有。</p>
          <a className="site-inline-link" href="#main">返回顶部<ArrowUp size={16} /></a>
        </div>
      </div>
    </footer>
    {dialog && <SiteDialog close={close} title={dialog.type === 'downloads' ? '更多下载方式' : dialog.type === 'install' ? '添加到主屏幕' : dialog.type === 'privacy' ? '隐私说明' : dialog.type === 'release' ? (release?.versionName || 'Android') + ' 更新内容' : dialog.type === 'announcements' ? '全部公告' : dialog.item.title}>
      {dialog.type === 'downloads' && <DownloadOptions />}
      {dialog.type === 'install' && <><IOSInstallSteps />{!isIOSDevice() && <div className="site-install-other"><strong>Android 与电脑</strong><p>使用浏览器菜单中的“安装应用”或“添加到主屏幕”；菜单名称可能因浏览器而有所不同。</p></div>}<a className="site-button site-button-blue" href={appUrl} onClick={close}>打开网页版<ArrowUpRight size={18} /></a><button className="site-inline-link" onClick={close}>我知道了</button></>}
      {dialog.type === 'privacy' && <div className="site-dialog-prose"><p>PSQ 在你主动登录后处理登录凭据、Phigros 存档、成绩、昵称、头像标识和课题模式信息，用于查询与展示你的成绩。</p><p>网页版通过同源服务连接 PSQ 后端；登录会话保存在加密的 HttpOnly Cookie 中，成绩、图片缓存及编辑草稿按账户保存在当前浏览器中。退出登录会清理该账户的本地缓存。</p><p>登录、存档查询、应用更新与源码访问会连接 TapTap、相关游戏服务、项目 API 及 GitHub。这些服务适用各自的隐私政策。</p><p>你可以在设置中清理缓存或退出登录，也可以通过浏览器设置删除站点数据。请妥善保管 SessionToken，不要将其提交到公开反馈或 Issue 中。</p><a className="site-inline-link" href={repository + '/blob/main/PRIVACY.md'} target="_blank" rel="noopener noreferrer">查看项目隐私说明<ExternalLink size={15} /></a></div>}
      {dialog.type === 'release' && <div className="site-dialog-prose">{release?.publishedAt && <p className="site-dialog-date">发布于 {dateLabel(release.publishedAt)}</p>}{release?.changelog.length ? <ul>{release.changelog.map((line, index) => <li key={index}>{line}</li>)}</ul> : <p>此版本暂无更新说明。</p>}{release && <a className="site-button site-button-blue" href={release.apkUrl} download><Download size={17} />下载 Android 版</a>}</div>}
      {dialog.type === 'announcements' && <div className="site-all-news">{announcements.map(item => <button key={item.id} onClick={() => setDialog({ type: 'announcement', item })}><span><small>{dateLabel(item.publishedAt)}</small><strong>{item.title}</strong></span><ArrowUpRight size={18} /></button>)}</div>}
      {dialog.type === 'announcement' && <article className="site-dialog-prose"><p className="site-dialog-date">{dateLabel(dialog.item.publishedAt)}</p><p className="site-announcement-body">{dialog.item.body}</p><button className="site-inline-link" onClick={() => setDialog({ type: 'announcements' })}>返回全部公告<ArrowRight size={14} /></button></article>}
    </SiteDialog>}
  </div>;
}
