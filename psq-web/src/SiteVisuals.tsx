import { useState } from 'react';
import { BatteryFull, ChartNoAxesColumn, ChevronRight, Ellipsis, House, Menu, Search, Signal, UserRound, Wifi } from 'lucide-react';
import { chartRks, scoreText } from './core';

// Closely spaced, phase-shifted curves form a continuous circular waveform.
// Build each path once, independent of the viewport size or theme.
function wavePath(layer: number) {
  const steps = 48;
  const points = Array.from({ length: steps }, (_, i) => {
    const angle = i * 2 * Math.PI / steps;
    const phase = layer * Math.PI;
    const radius = 260 + 13 * Math.sin(3 * angle + phase) + 9 * Math.sin(5 * angle - phase * 1.2)
      + 7 * Math.sin(2 * angle + phase * .5) + 9 * layer;
    return [320 + radius * Math.cos(angle), 320 + radius * Math.sin(angle)];
  });
  let path = '';
  for (let i = 0; i <= steps; i++) {
    const [x, y] = points[i % steps];
    const [nextX, nextY] = points[(i + 1) % steps];
    const mid = ((x + nextX) / 2).toFixed(1) + ' ' + ((y + nextY) / 2).toFixed(1);
    path += (i ? 'Q' + x.toFixed(1) + ' ' + y.toFixed(1) + ' ' : 'M') + mid;
  }
  return path + 'Z';
}

const waves = Array.from({ length: 26 }, (_, index) => wavePath(index / 12.5 - 1));

export function ScoreOrbit() {
  return <svg className="score-orbit" viewBox="0 0 640 640" fill="none" aria-hidden="true">
    <defs>
      <linearGradient id="orbit-spectrum" x1="0" y1="0" x2=".86" y2="1">
        <stop stopColor="var(--orbit-a)" />
        <stop offset=".25" stopColor="var(--orbit-b)" />
        <stop offset=".52" stopColor="var(--site-blue)" />
        <stop offset=".74" stopColor="var(--orbit-a)" />
        <stop offset="1" stopColor="var(--orbit-b)" />
      </linearGradient>
      <radialGradient id="orbit-light">
        <stop offset=".64" stopColor="var(--site-blue)" stopOpacity="0" />
        <stop offset=".85" stopColor="var(--orbit-b)" stopOpacity=".16" />
        <stop offset="1" stopColor="var(--orbit-b)" stopOpacity="0" />
      </radialGradient>
    </defs>
    <circle cx="320" cy="320" r="310" fill="url(#orbit-light)" />
    <g stroke="currentColor">
      <circle cx="320" cy="320" r="306" opacity=".15" />
      <circle cx="320" cy="320" r="296" pathLength="180" strokeDasharray=".12 .88" strokeWidth="5" opacity=".28" />
      <circle cx="320" cy="320" r="222" opacity=".15" />
      <circle cx="320" cy="320" r="230" pathLength="120" strokeDasharray=".25 .75" opacity=".32" />
    </g>
    <g stroke="url(#orbit-spectrum)">
      {waves.map((d, index) => <path key={index} d={d} opacity={index % 6 === 0 ? .84 : .46} strokeWidth={index % 6 === 0 ? 1.6 : .85} />)}
    </g>
    <g fill="currentColor">
      {[12, 63, 119, 204, 242, 298].map((angle, i) => <g key={angle} transform={'rotate(' + angle + ' 320 320)'}>
        <circle cx="320" cy="14" r={i % 2 ? 8 : 5} opacity=".15" />
        <circle cx="320" cy="14" r={i % 2 ? 4 : 2.5} />
      </g>)}
    </g>
  </svg>;
}

const pages = [
  { label: '概览', icon: House, detail: '查看当前 RKS、课题等级和近期变化。' },
  { label: '成绩', icon: ChartNoAxesColumn, detail: '在 B30 和 P30 间切换，比较最佳成绩与满分成绩。' },
  { label: '单曲', icon: Search, detail: '对照同一首歌不同难度的定数、分数和准确率。' },
  { label: '更多', icon: Ellipsis, detail: '查定数、计算 RKS，或挑战 RKS 猜猜乐。' },
  { label: '菜单', icon: Menu, detail: '生成成绩图、分析成绩，管理你的偏好设置。' },
] as const;
type Page = typeof pages[number]['label'];

const sample = [
  { name: "Rrhar'il", level: 'AT', constant: 17.6, accuracy: 99.5, score: 995500 },
  { name: 'Stasis', level: 'AT', constant: 16.7, accuracy: 100, score: 1000000 },
  { name: 'Chronostasis', level: 'IN', constant: 16, accuracy: 100, score: 1000000 },
  { name: 'Stasis', level: 'IN', constant: 15.3, accuracy: 100, score: 1000000 },
];
const moreLinks = [['定数表', 'constants'], ['RKS 计算器', 'calculator'], ['每日签到', 'checkin'], ['RKS 猜猜乐', 'guess'], ['排行榜', 'leaderboard']];
const menuLinks = [['成绩图生成', 'image'], ['成绩分析', 'analysis'], ['成就', 'achievement'], ['反馈建议', 'feedback'], ['设置', 'settings']];

// Map the sample history to the four horizontal grid lines (15.96 to 15.32).
const history = [15.4216, 15.45, 15.51, 15.56, 15.59, 15.58, 15.66, 15.7, 15.72, 15.78, 15.8612, 15.8476];
const trend = history.map((value, i) => ({
  x: 5 + i * 197 / (history.length - 1),
  y: 1 + (15.96 - value) * 108 / (15.96 - 15.32),
}));
const points = trend.map(({ x, y }) => x + ',' + y).join(' ');
const latest = trend[trend.length - 1];
function Overview() {
  return <>
    <div className="demo-player">
      <span><UserRound size={19} /></span>
      <div>PSQ<small>示例存档</small></div>
    </div>
    <div className="demo-stats">
      <small>Ranking Score</small><div className="demo-rks">15.8476</div>
      <div className="demo-pair">
        <div><small>P30 RKS</small>15.3640</div>
        <div><small>课题模式</small>彩08</div>
      </div>
    </div>
    <div className="demo-trend">
      <div><strong>RKS 趋势图</strong><span>近 30 天</span></div>
      <div className="demo-plot" role="img" aria-label="示例存档近 30 天 RKS 上升 0.4260，达到 15.8476">
        <div aria-hidden="true"><span>15.96</span><span>15.75</span><span>15.54</span><span>15.32</span></div>
        <svg viewBox="0 0 209 112" preserveAspectRatio="none" aria-hidden="true">
          <defs><linearGradient id="rks-area" x1="0" y1="0" x2="0" y2="1">
            <stop stopColor="currentColor" stopOpacity=".18" /><stop offset="1" stopColor="currentColor" stopOpacity="0" />
          </linearGradient></defs>
          <path d="M0 1H209 M0 37H209 M0 73H209 M0 109H209" stroke="currentColor" strokeOpacity=".1" />
          <polygon points={points + ' 202,109 5,109'} fill="url(#rks-area)" />
          <polyline points={points} stroke="currentColor" strokeWidth="2.1" strokeLinejoin="round" fill="none" />
          {trend.map(({ x, y }) => <circle key={x} cx={x} cy={y} r="2" fill="currentColor" />)}
          <circle cx={latest.x} cy={latest.y} r="7" fill="currentColor" opacity=".16" />
          <circle cx={latest.x} cy={latest.y} r="3.5" fill="currentColor" stroke="var(--surface)" />
        </svg>
      </div>
      <div className="demo-dates"><span>10.24</span><span>11.21</span></div>
    </div>
  </>;
}

function ScoreList({ single }: { single: boolean }) {
  const [mode, setMode] = useState('B30');
  const songs = single ? sample.filter(song => song.name === 'Stasis') : sample.filter(song => mode === 'B30' || song.accuracy === 100);
  return <>
    {single ? <div className="demo-song"><strong>Stasis</strong><small>Maozon</small></div> :
      <div className="site-preview-tabs" role="group" aria-label="预览成绩列表">
        {['B30', 'P30'].map(label => <button key={label} aria-pressed={mode === label} onClick={() => setMode(label)}>{label}</button>)}
      </div>}
    {songs.map((song, index) =>
      <div className="demo-row" key={song.name + song.level}>
        <span>{index + 1}</span>
        <div className="site-preview-song-title"><strong>{song.name}</strong><small>{song.level} {song.constant.toFixed(1)} · {scoreText(song.score)}</small>
          <small>ACC {song.accuracy.toFixed(4)}% · {song.accuracy === 100 ? 'AP' : 'FC'}</small>
        </div>
        <div>{chartRks(song.constant, song.accuracy).toFixed(4)}<small>RKS</small></div>
      </div>)}
  </>;
}

export function ProductPreview() {
  const [page, setPage] = useState<Page>('概览');
  return <>
    <div className="preview-options">
      <h2>应用预览</h2>
      <div role="group" aria-label="选择预览页面">
        {pages.map(({ label, detail, icon: Icon }) => <button key={label} aria-pressed={page === label} onClick={() => setPage(label)}>
          <span className="preview-icon"><Icon size={22} /></span><span><strong>{label}</strong><small>{detail}</small></span><ChevronRight size={18} />
        </button>)}
      </div>
    </div>
    <section className="site-preview" aria-label="PSQ 应用交互预览">
      <div className="demo-screen">
        <div className="demo-status" aria-hidden="true"><span>12:00</span><Signal size={13} /><Wifi size={13} /><BatteryFull size={17} /></div>
        <div className="demo-body">
          <strong className="demo-title">{page}</strong>
          <small>{page === '概览' ? 'TapTap · 大陆版' : page === '成绩' || page === '单曲' ? '示例存档 · RKS 15.8476' : '在网页版打开'}</small>
          {page === '概览' ? <Overview /> : page === '成绩' || page === '单曲' ? <ScoreList single={page === '单曲'} /> :
            <div className="demo-links">{(page === '更多' ? moreLinks : menuLinks).map(([title, path]) =>
              <a key={path} href={'/app/#' + path}>{title}<ChevronRight size={16} /></a>)}</div>}
        </div>
        <div className="demo-nav" role="group" aria-label="切换应用预览">
          {pages.map(({ label, icon: Icon }) => <button key={label} aria-pressed={page === label} onClick={() => setPage(label)}>
            <Icon size={17} strokeWidth={page === label ? 2.6 : 2} />{label}
          </button>)}
        </div>
      </div>
    </section>
  </>;
}
