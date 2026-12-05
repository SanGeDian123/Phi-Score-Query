import { ExternalLink, HandHeart } from 'lucide-react';
import { Modal } from './components';
import { supportUrl } from './sponsors';
import './support.css';

export function SponsorNickname({ name, sponsorHighlight }: { name: string; sponsorHighlight?: boolean }) {
  if (!sponsorHighlight) return <>{name}</>;
  return <span className="sponsor-nickname">{name}</span>;
}

export function SupportButton({ onClick }: { onClick: () => void }) {
  return <button type="button" className="button support-entry" onClick={onClick}>
    <HandHeart size={17} aria-hidden />爱发电
  </button>;
}

export function SupportDialog({ onClose }: { onClose: () => void }) {
  return <Modal title="支持我们" className="support-dialog" onClose={onClose}>{close => <>
    <div className="support-visual" aria-hidden><HandHeart size={34} /></div>
    <p className="muted">赞助用于 PSQ 开发与服务器维护。</p>
    <section className="support-benefits stack">
      <h3>赞助者特权</h3>
      <SponsorNickname name="玩家昵称" sponsorHighlight />
      <ul className="support-perks muted small">
        <li>公开昵称显示为金色，可在设置中关闭。</li>
        <li>昵称列入「关于」页的赞助者名单。</li>
        <li>优先安排实现新功能或优化建议。</li>
      </ul>
    </section>
    <div className="modal-actions">
      <button type="button" className="text-button" onClick={close}>关闭</button>
      <a className="button support-action" href={supportUrl} target="_blank" rel="noreferrer" onClick={close}>前往爱发电<ExternalLink size={16} aria-hidden /></a>
    </div>
  </>}</Modal>;
}
