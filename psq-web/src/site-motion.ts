import { useEffect, type RefObject } from 'react';

export function useSiteMotion(ref: RefObject<HTMLDivElement | null>) {
  useEffect(() => {
    const root = ref.current;
    if (!root) return;
    const links = [...root.querySelectorAll<HTMLAnchorElement>('[data-section-link]')];
    const sections = links.map(link => document.getElementById(link.dataset.sectionLink!));
    const orbit = root.querySelector('.orbit-stage');
    const observer = typeof IntersectionObserver !== 'undefined' ? new IntersectionObserver(([entry]) => {
      orbit?.classList.toggle('is-offscreen', !entry.isIntersecting);
    }) : null;
    if (orbit) observer?.observe(orbit);
    const syncVisibility = () => root.classList.toggle('motion-paused', document.hidden);
    syncVisibility();
    document.addEventListener('visibilitychange', syncVisibility);
    let frame = 0;
    function update() {
      frame = 0;
      const at = Math.min(180, window.innerHeight / 3);
      let selected = '';
      for (const section of sections) {
        if (!section) continue;
        const box = section.getBoundingClientRect();
        if (box.top <= at && box.bottom > at && !selected) selected = section.id;
      }
      // News and FAQ share a row on wide screens. Honor the selected anchor there.
      const anchored = sections.find(section => section && '#' + section.id === location.hash);
      if (anchored) {
        const box = anchored.getBoundingClientRect();
        if (box.top <= at && box.bottom > at) selected = anchored.id;
      }
      for (const link of links) {
        if (link.dataset.sectionLink === selected) link.setAttribute('aria-current', 'location');
        else link.removeAttribute('aria-current');
      }
    }
    function schedule() { if (!frame) frame = requestAnimationFrame(update); }
    update();
    window.addEventListener('scroll', schedule, { passive: true });
    window.addEventListener('resize', schedule);
    window.addEventListener('hashchange', schedule);
    return () => {
      observer?.disconnect();
      document.removeEventListener('visibilitychange', syncVisibility);
      cancelAnimationFrame(frame);
      window.removeEventListener('scroll', schedule);
      window.removeEventListener('resize', schedule);
      window.removeEventListener('hashchange', schedule);
    };
  }, [ref]);
}
