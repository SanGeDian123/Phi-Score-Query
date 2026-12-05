import { localRead, localWrite } from './storage';

export const supportUrl = 'https://afdian.com/a/TripleDots';
const historyKey = 'sponsor-prompt-history';
const repeatInterval = 48 * 60 * 60 * 1000;
const openingThreshold = 5;
const repeatVisits = 10;
const readHistory = () => localRead(historyKey, { visits: 0, lastPrompt: 0 });

export const lastSponsorPrompt = () => readHistory().lastPrompt;

export function claimSponsorVisit(now = Date.now()) {
  const { visits, lastPrompt } = readHistory();
  const show = lastPrompt ? visits >= repeatVisits && now - lastPrompt > repeatInterval : visits >= openingThreshold - 1;
  if (show) localWrite(historyKey, { visits: 0, lastPrompt: now });
  else if (!lastPrompt) localWrite(historyKey, { visits: visits + 1, lastPrompt });
  return show;
}

export function completeSponsorVisit(lastPromptAtOpen: number) {
  const { visits, lastPrompt } = readHistory();
  if (lastPrompt && lastPrompt === lastPromptAtOpen && visits < repeatVisits) {
    localWrite(historyKey, { visits: visits + 1, lastPrompt });
  }
}
