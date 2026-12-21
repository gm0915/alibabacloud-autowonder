export type FontScale = 'standard' | 'large' | 'xlarge';

export const FONT_SCALE_KEY = 'autowonder.fontScale';
export const DEFAULT_FONT_SCALE: FontScale = 'standard';
/** Preset identifiers only — never used as a whole-DOM scale factor. */
export const FONT_SCALE_FACTORS: Record<FontScale, number> = { standard: 1, large: 1.1, xlarge: 1.25 };

export interface FontScaleMetrics {
  /** Continuous text increment in px: 0 / 1 / 2. */
  fontBoost: number;
  /** Regular absolute line-height and text-control height increment: 0 / 2 / 4. */
  lineBoost: number;
  heightBoost: number;
  /** Statistics keep a flatter font ladder: 0 / 0 / 2. */
  statFontBoost: number;
  chartFont: number;
  chartLine: number;
  microFont: number;
  microLine: number;
  tableFont: number;
  tableLine: number;
  bodyFont: number;
  bodyLine: number;
  cardFont: number;
  cardLine: number;
  pageFont: number;
  pageLine: number;
  statFont: number;
  statLine: number;
  controlHeight: number;
  controlHeightSM: number;
  controlHeightLG: number;
  loginControlHeight: number;
  tagHeight: number;
  tagLine: number;
  heading1Font: number;
  heading1Line: number;
  heading2Font: number;
  heading2Line: number;
  heading3Font: number;
  heading3Line: number;
  heading4Font: number;
  heading4Line: number;
  heading5Font: number;
  heading5Line: number;
}

export function normalizeFontScale(value: unknown): FontScale {
  return value === 'standard' || value === 'large' || value === 'xlarge' ? value : DEFAULT_FONT_SCALE;
}

export function readFontScale(): FontScale {
  try {
    return normalizeFontScale(localStorage.getItem(FONT_SCALE_KEY));
  } catch {
    return DEFAULT_FONT_SCALE;
  }
}

export function getFontScaleMetrics(scale: FontScale): FontScaleMetrics {
  const fontBoost = scale === 'xlarge' ? 2 : scale === 'large' ? 1 : 0;
  const lineBoost = scale === 'xlarge' ? 4 : scale === 'large' ? 2 : 0;
  const heightBoost = lineBoost;
  const statFontBoost = scale === 'xlarge' ? 2 : 0;
  return {
    fontBoost, lineBoost, heightBoost, statFontBoost,
    chartFont: 10 + fontBoost, chartLine: 14 + lineBoost,
    microFont: 11 + fontBoost, microLine: 16 + lineBoost,
    tableFont: 12 + fontBoost, tableLine: 18 + lineBoost,
    bodyFont: 13 + fontBoost, bodyLine: 20 + lineBoost,
    cardFont: 14 + fontBoost, cardLine: 20 + lineBoost,
    pageFont: 16 + fontBoost, pageLine: 24 + lineBoost,
    statFont: 24 + statFontBoost, statLine: 30 + lineBoost,
    controlHeight: 32 + heightBoost, controlHeightSM: 26 + heightBoost, controlHeightLG: 40 + heightBoost,
    loginControlHeight: 36 + heightBoost, tagHeight: 22 + heightBoost, tagLine: 20 + lineBoost,
    heading1Font: 34 + fontBoost, heading1Line: 42 + lineBoost,
    heading2Font: 28 + fontBoost, heading2Line: 36 + lineBoost,
    heading3Font: 22 + fontBoost, heading3Line: 30 + lineBoost,
    heading4Font: 18 + fontBoost, heading4Line: 26 + lineBoost,
    heading5Font: 14 + fontBoost, heading5Line: 22 + lineBoost,
  };
}

/** Root-level pixel increments consumed by calc() in shared CSS and chart renderers. */
export function getFontScaleVariables(scale: FontScale): Record<string, string> {
  const metrics = getFontScaleMetrics(scale);
  return {
    '--aw-font-boost': `${metrics.fontBoost}px`,
    '--aw-line-boost': `${metrics.lineBoost}px`,
    '--aw-height-boost': `${metrics.heightBoost}px`,
    '--aw-stat-font-boost': `${metrics.statFontBoost}px`,
  };
}