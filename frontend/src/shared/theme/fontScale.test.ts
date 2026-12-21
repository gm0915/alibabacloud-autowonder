import { describe, expect, it, vi } from 'vitest';
import { DEFAULT_FONT_SCALE, FONT_SCALE_KEY, getFontScaleMetrics, getFontScaleVariables, normalizeFontScale, readFontScale } from './fontScale';

describe('fontScale', () => {
  it('keeps every valid preset and normalizes missing or illegal values to standard', () => {
    expect(normalizeFontScale('standard')).toBe('standard');
    expect(normalizeFontScale('large')).toBe('large');
    expect(normalizeFontScale('xlarge')).toBe('xlarge');
    expect(normalizeFontScale(null)).toBe(DEFAULT_FONT_SCALE);
    expect(normalizeFontScale('')).toBe('standard');
    expect(normalizeFontScale('huge')).toBe('standard');
    expect(normalizeFontScale(1.25)).toBe('standard');
  });

  it('reads the browser preference and falls back when storage is denied', () => {
    localStorage.setItem(FONT_SCALE_KEY, 'xlarge');
    expect(readFontScale()).toBe('xlarge');
    localStorage.setItem(FONT_SCALE_KEY, 'nonsense');
    expect(readFontScale()).toBe('standard');
    localStorage.removeItem(FONT_SCALE_KEY);
    expect(readFontScale()).toBe('standard');
    const spy = vi.spyOn(localStorage, 'getItem').mockImplementation(() => { throw new Error('blocked'); });
    expect(readFontScale()).toBe('standard');
    spy.mockRestore();
  });

  it('applies the documented 0/1/2 font and 0/2/4 line & height increments', () => {
    const standard = getFontScaleMetrics('standard');
    const large = getFontScaleMetrics('large');
    const xlarge = getFontScaleMetrics('xlarge');
    expect([standard.fontBoost, large.fontBoost, xlarge.fontBoost]).toEqual([0, 1, 2]);
    expect([standard.lineBoost, large.lineBoost, xlarge.lineBoost]).toEqual([0, 2, 4]);
    expect([standard.heightBoost, large.heightBoost, xlarge.heightBoost]).toEqual([0, 2, 4]);
    expect([standard.statFontBoost, large.statFontBoost, xlarge.statFontBoost]).toEqual([0, 0, 2]);
  });

  it('walks each semantic role through the standard / large / xlarge ladder', () => {
    const s = getFontScaleMetrics('standard');
    const l = getFontScaleMetrics('large');
    const x = getFontScaleMetrics('xlarge');
    expect([s.chartFont, l.chartFont, x.chartFont]).toEqual([10, 11, 12]);
    expect([s.chartLine, l.chartLine, x.chartLine]).toEqual([14, 16, 18]);
    expect([s.microFont, l.microFont, x.microFont]).toEqual([11, 12, 13]);
    expect([s.tableFont, l.tableFont, x.tableFont]).toEqual([12, 13, 14]);
    expect([s.tableLine, l.tableLine, x.tableLine]).toEqual([18, 20, 22]);
    expect([s.bodyFont, l.bodyFont, x.bodyFont]).toEqual([13, 14, 15]);
    expect([s.bodyLine, l.bodyLine, x.bodyLine]).toEqual([20, 22, 24]);
    expect([s.cardFont, l.cardFont, x.cardFont]).toEqual([14, 15, 16]);
    expect([s.pageFont, l.pageFont, x.pageFont]).toEqual([16, 17, 18]);
    expect([s.pageLine, l.pageLine, x.pageLine]).toEqual([24, 26, 28]);
    expect([s.statFont, l.statFont, x.statFont]).toEqual([24, 24, 26]);
    expect([s.statLine, l.statLine, x.statLine]).toEqual([30, 32, 34]);
    expect([s.controlHeight, l.controlHeight, x.controlHeight]).toEqual([32, 34, 36]);
    expect([s.controlHeightSM, l.controlHeightSM, x.controlHeightSM]).toEqual([26, 28, 30]);
    expect([s.loginControlHeight, l.loginControlHeight, x.loginControlHeight]).toEqual([36, 38, 40]);
    expect([s.tagHeight, l.tagHeight, x.tagHeight]).toEqual([22, 24, 26]);
    expect([s.tagLine, l.tagLine, x.tagLine]).toEqual([20, 22, 24]);
  });

  it('keeps antd headings explicit instead of deriving them from the seed size', () => {
    const s = getFontScaleMetrics('standard');
    const l = getFontScaleMetrics('large');
    const x = getFontScaleMetrics('xlarge');
    const fonts = (key: 'heading1Font' | 'heading2Font' | 'heading3Font' | 'heading4Font' | 'heading5Font') => [s[key], l[key], x[key]];
    expect(fonts('heading1Font')).toEqual([34, 35, 36]);
    expect(fonts('heading2Font')).toEqual([28, 29, 30]);
    expect(fonts('heading3Font')).toEqual([22, 23, 24]);
    expect(fonts('heading4Font')).toEqual([18, 19, 20]);
    expect(fonts('heading5Font')).toEqual([14, 15, 16]);
    expect([s.heading1Line, l.heading1Line, x.heading1Line]).toEqual([42, 44, 46]);
    expect([s.heading5Line, l.heading5Line, x.heading5Line]).toEqual([22, 24, 26]);
  });

  it('exposes only the pixel increments as CSS variables', () => {
    expect(getFontScaleVariables('standard')).toEqual({
      '--aw-font-boost': '0px', '--aw-line-boost': '0px', '--aw-height-boost': '0px', '--aw-stat-font-boost': '0px',
    });
    expect(getFontScaleVariables('large')).toEqual({
      '--aw-font-boost': '1px', '--aw-line-boost': '2px', '--aw-height-boost': '2px', '--aw-stat-font-boost': '0px',
    });
    expect(getFontScaleVariables('xlarge')).toEqual({
      '--aw-font-boost': '2px', '--aw-line-boost': '4px', '--aw-height-boost': '4px', '--aw-stat-font-boost': '2px',
    });
  });
});