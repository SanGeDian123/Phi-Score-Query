export type AnalysisChart = { songId: string; songName: string; difficulty: string; rks: number };
export type AnalysisAxis = { id: string; name: string; score: number | null; sampleCount: number; supporterCount: number; preliminary: boolean; representatives: AnalysisChart[]; contributors?: (AnalysisChart & { weight: number })[] };
export type AnalysisTag = { id: string; name: string; score: number | null; preliminary: boolean; sampleCount: number; supporterCount: number; rankingScore?: number; difficultyMatched?: boolean; representatives?: AnalysisChart[] };
export type Analysis = { algorithmVersion: string; version: number; dataVersion: number; saveUpdatedAt: string | null; sampleCount: number; coveredCount: number; axisMax: number; axes: AnalysisAxis[]; strengths: string[]; weaknesses: string[]; tagStats?: AnalysisTag[]; strongestTags?: string[]; weakestTags?: string[]; tagStatus?: string; tagSampleCount?: number; tagSuggestions?: AnalysisChart[] };
export const axisCharts = (axis: AnalysisAxis) => axis.contributors?.length ? axis.contributors : axis.representatives;
export const identifiedTags = (data: Analysis) => (data.tagStats || []).filter(t => t.score != null && Number.isFinite(t.score));
export function rankedTags(data: Analysis, strong: boolean) {
  const tags = identifiedTags(data), ids = strong ? data.strongestTags || [] : data.weakestTags || [];
  return [...new Set(ids)].filter(id => strong || !data.strongestTags?.includes(id)).flatMap(id => { const tag = tags.find(t => t.id === id); return tag ? [tag] : []; }).slice(0, 3);
}
export function tagEmptyMessage(status?: string) {
  return ({ single: '暂无其他词条可比较', tied: '表现接近', close: '表现接近', no_scores: '暂无可分析的成绩', no_tags: '相关谱面尚无标签' } as Record<string, string>)[status || ''] || '请升级服务器以使用词条分析';
}
export function radarScale(axes: AnalysisAxis[], tendency: boolean, max: number) {
  const values = axes.flatMap(a => a.score != null && Number.isFinite(a.score) ? [a.score] : []);
  const relative = tendency && values.length >= 2;
  const mean = values.reduce((a, b) => a + b, 0) / Math.max(1, values.length);
  const range = Math.max(.5, Math.ceil(Math.max(0, ...values.map(v => Math.abs(v - mean))) * 1.15 / .25) * .25);
  return { relative, ratio: (score: number) => Math.max(0, Math.min(1, relative ? .5 + (score - mean) / (2 * range) : score / Math.max(1, max))) };
}
export const analysisImageKey = (account: string | null, data: Analysis | null) => data ? [account, data.algorithmVersion, data.version, data.dataVersion, data.saveUpdatedAt].join('|') : '';
