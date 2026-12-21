import { theme, type ThemeConfig } from 'antd';
import { DEFAULT_FONT_SCALE, getFontScaleMetrics, type FontScale } from './fontScale';

export type AppearanceMode = 'dark' | 'light' | 'system';
export type ResolvedAppearance = Exclude<AppearanceMode, 'system'>;
export const APPEARANCE_KEY = 'autowonder.appearance';
export const DEFAULT_APPEARANCE = 'light' as const;
export function normalizeAppearance(value: unknown): AppearanceMode {
  return value === 'dark' || value === 'light' || value === 'system' ? value : DEFAULT_APPEARANCE;
}
export function resolveAppearance(mode: AppearanceMode, systemDark: boolean): ResolvedAppearance {
  return mode === 'system' ? (systemDark ? 'dark' : 'light') : mode;
}
// Windows 上 Chrome/Firefox/Chromium 衍生仍是非浮层滚动条；Win11 Edge 已是浮层，保持系统默认。
export function shouldThinScrollbars(userAgent: string): boolean {
  return /Windows/i.test(userAgent) && !/Edg\//i.test(userAgent);
}
function rgb(hex: string) { return [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16)); }
function luminance(hex: string) {
  const c = rgb(hex).map(v => { const n = v / 255; return n <= .04045 ? n / 12.92 : ((n + .055) / 1.055) ** 2.4; });
  return c[0] * .2126 + c[1] * .7152 + c[2] * .0722;
}
export function contrastRatio(a: string, b: string) {
  const x = luminance(a), y = luminance(b);
  return (Math.max(x, y) + .05) / (Math.min(x, y) + .05);
}
function toHex(parts: number[]) {
  return '#' + parts.map(v => Math.max(0, Math.min(255, Math.round(v))).toString(16).padStart(2, '0')).join('');
}
function mix(hex: string, target: string, amount: number) {
  const end = rgb(target);
  return toHex(rgb(hex).map((v, i) => v * (1 - amount) + end[i] * amount));
}
function rgbToHsl(r: number, g: number, b: number) {
  const rn = r / 255, gn = g / 255, bn = b / 255;
  const max = Math.max(rn, gn, bn), min = Math.min(rn, gn, bn);
  const l = (max + min) / 2;
  let s = 0, h = 0;
  if (max !== min) {
    const d = max - min;
    s = l > .5 ? d / (2 - max - min) : d / (max + min);
    if (max === rn) h = (gn - bn) / d + (gn < bn ? 6 : 0);
    else if (max === gn) h = (bn - rn) / d + 2;
    else h = (rn - gn) / d + 4;
    h /= 6;
  }
  return [h, s, l];
}
function hslToHex(h: number, s: number, l: number) {
  const f = (n: number) => {
    const k = (n + h * 12) % 12;
    const a = s * Math.min(l, 1 - l);
    return l - a * Math.max(-1, Math.min(k - 3, Math.min(9 - k, 1)));
  };
  return toHex([f(0) * 255, f(8) * 255, f(4) * 255]);
}
export const FONT_FAMILY = '-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Hiragino Sans GB","Microsoft YaHei","Helvetica Neue",Helvetica,Arial,sans-serif';
export const FONT_FAMILY_MONO = 'ui-monospace,SFMono-Regular,"SF Mono",Menlo,Consolas,"Liberation Mono","Courier New",monospace';
// The redesign default preset walks a fixed ladder instead of mix() derivation, so both modes stay on-spec.
const DEFAULT_ACCENT = '#0064c8';
// Keep in sync with brandingApi.THEME_PRESETS (lowercased); avoids a UI-layer import here.
export const PRESET_COLORS = new Set([
  '#0064c8', '#f97316', '#2563eb', '#059669', '#4f46e5', '#e11d48',
  '#0891b2', '#d97706', '#7c3aed', '#374151', '#0f766e', '#ae5741',
  '#a45469', '#876389', '#5a728c', '#478167', '#727a41', '#876952',
  '#47709b', '#927020',
]);
function deriveReadableLight(accent: string, panel: string) {
  if (contrastRatio(accent, panel) >= 4.5) return accent;
  const [r, g, b] = rgb(accent);
  const [h, s, baseL] = rgbToHsl(r, g, b);
  let l = baseL;
  let fill = hslToHex(h, s, l);
  while (contrastRatio(fill, panel) < 4.5 && l > 0) {
    l = Math.max(0, l - .005);
    fill = hslToHex(h, s, l);
  }
  return fill;
}
function deriveReadableDark(accent: string, panel: string) {
  if (contrastRatio(accent, panel) >= 4.5) return accent;
  let c = accent;
  for (let i = 0; i < 60 && contrastRatio(c, panel) < 4.5; i++) c = mix(c, '#ffffff', .04);
  return c;
}
export function getAppearanceVariables(mode: ResolvedAppearance, color: string): Record<string, string> {
  const dark = mode === 'dark';
  const accent = /^#[\da-f]{6}$/i.test(color) ? color.toLowerCase() : DEFAULT_ACCENT;
  const isDefaultBlue = accent === DEFAULT_ACCENT;
  const isPreset = PRESET_COLORS.has(accent);
  const panel = dark ? '#1b2329' : '#ffffff';
  // Presets keep the brand fill with white ink; customer colors keep adaptive ink.
  const darkInk = contrastRatio(accent, '#171e23') >= 4.5 ? '#171e23' : '#000000';
  const adaptiveInk = contrastRatio(accent, '#ffffff') >= contrastRatio(accent, darkInk) ? '#ffffff' : darkInk;
  const ink = dark && isDefaultBlue ? '#0d1620' : isPreset ? '#ffffff' : adaptiveInk;
  const away = ink === '#ffffff' ? '#000000' : '#ffffff';
  const primary = dark && isDefaultBlue ? '#339dff' : accent;
  const primaryHover = isDefaultBlue ? (dark ? '#5cadff' : '#0052a4') : isPreset ? mix(accent, '#000000', .07) : mix(primary, away, .07);
  const primaryActive = isDefaultBlue ? (dark ? '#2e8ff0' : '#004385') : isPreset ? mix(accent, '#000000', .14) : mix(primary, away, .14);
  const accentRgb = rgb(accent).join(',');
  const primaryWeak = isDefaultBlue ? (dark ? 'rgba(51,157,255,.14)' : '#eff3f8') : `rgba(${accentRgb},.13)`;
  const primaryFaint = isDefaultBlue ? (dark ? 'rgba(51,157,255,.08)' : '#f7f9fa') : `rgba(${accentRgb},.07)`;
  const accentText = isDefaultBlue ? primary : dark ? deriveReadableDark(accent, panel) : deriveReadableLight(accent, panel);
  return {
    '--aw-accent': accent, '--aw-accent-rgb': accentRgb, '--aw-accent-text': accentText,
    '--aw-primary': primary, '--aw-primary-hover': primaryHover, '--aw-primary-active': primaryActive, '--aw-primary-ink': ink,
    '--aw-primary-weak': primaryWeak, '--aw-primary-faint': primaryFaint,
    '--aw-bg': dark ? '#171e23' : '#f6f6f6', '--aw-panel': panel, '--aw-sidebar': dark ? '#222a31' : '#ffffff',
    '--aw-raised': dark ? '#263039' : '#fafafa', '--aw-field': dark ? '#1a232a' : '#ffffff',
    '--aw-border': dark ? '#34404a' : '#e5e5e5', '--aw-scrollbar-thumb': dark ? '#6b7884' : '#a8a8a8', '--aw-text': dark ? '#f1f3f5' : '#333333', '--aw-muted': dark ? '#b9c4ce' : '#555555',
    '--aw-text-2': dark ? '#b9c4ce' : '#555555', '--aw-text-3': dark ? '#8d99a6' : '#808080', '--aw-text-disabled': dark ? '#5d6a76' : '#aaaaaa',
    '--aw-gray-bg': dark ? '#263039' : '#f6f6f6', '--aw-canvas': dark ? '#171e23' : '#f6f6f6', '--aw-header-bg': dark ? '#263039' : '#fafafa',
    '--aw-button': dark ? '#28323b' : '#ffffff', '--aw-button-hover': dark ? '#34414c' : '#ffffff', '--aw-button-active': dark ? '#202a32' : '#ffffff',
    '--aw-info': dark ? '#8cbcff' : '#175bc0',
    '--aw-error': dark ? '#ff938f' : '#e00000', '--aw-error-deep': dark ? '#ffb0ad' : '#b90000', '--aw-error-bg': dark ? 'rgba(255,147,143,.14)' : '#ffeaea',
    '--aw-warning': dark ? '#f5cc58' : '#ffd813', '--aw-warning-deep': dark ? '#ffdd6e' : '#967d00', '--aw-warning-bg': dark ? 'rgba(245,204,88,.14)' : '#fff9d9',
    '--aw-success': dark ? '#49d8a2' : '#009431', '--aw-success-deep': dark ? '#7fe0bc' : '#007a29', '--aw-success-bg': dark ? 'rgba(73,216,162,.14)' : '#e4ffed',
    '--aw-ai': dark ? '#9d8cff' : '#6a4cff', '--aw-ai-bg': dark ? 'rgba(157,140,255,.16)' : '#f0ebff',
    '--aw-link': accentText,
    '--aw-font-mono': FONT_FAMILY_MONO,
    '--aw-shadow-card': '0 1px 2px rgba(0,0,0,.04)', '--aw-shadow-menu': '0 4px 8px rgba(0,0,0,.16)', '--aw-shadow-modal': '0 8px 24px rgba(0,0,0,.16)',
    '--aw-glass': dark ? 'rgba(32,43,53,.88)' : 'rgba(246,250,255,.88)',
  };
}
export function createAppearanceTheme(mode: ResolvedAppearance, accent: string, scale: FontScale = DEFAULT_FONT_SCALE): ThemeConfig {
  const v = getAppearanceVariables(mode, accent);
  const dark = mode === 'dark';
  // Explicit ladder: only editing the seed makes antd 5 derive oversized H1/H5 titles.
  const f = getFontScaleMetrics(scale);
  return {
    algorithm: (seed, map) => ({
      ...(mode === 'dark' ? theme.darkAlgorithm : theme.defaultAlgorithm)(seed, map),
      colorPrimary: v['--aw-accent-text'], colorPrimaryHover: v['--aw-accent-text'], colorPrimaryActive: v['--aw-accent-text'],
      colorLink: v['--aw-accent-text'], colorLinkHover: v['--aw-primary-hover'], colorLinkActive: v['--aw-primary-active'],
    }),
    token: {
      // Keep popup lifecycle independent of OS motion settings and runtime toggles.
      motion: false,
      colorPrimary: v['--aw-accent-text'], colorLink: v['--aw-accent-text'], colorLinkHover: v['--aw-primary-hover'], colorLinkActive: v['--aw-primary-active'], colorBgBase: v['--aw-bg'], colorBgLayout: v['--aw-bg'],
      // 原型 .input:focus 聚焦环：0 0 0 2px rgba(primary,.12)（暗色用暗档 primary 的 .2）。
      controlOutline: dark ? `rgba(${rgb(v['--aw-primary']).join(',')},.2)` : `rgba(${v['--aw-accent-rgb']},.12)`,
      colorBgContainer: v['--aw-panel'], colorBgElevated: v['--aw-panel'], colorText: v['--aw-text'], colorTextSecondary: v['--aw-text-2'], colorTextTertiary: v['--aw-text-3'], colorTextDisabled: v['--aw-text-disabled'],
      colorBorder: v['--aw-border'], colorBorderSecondary: v['--aw-border'], colorFillAlter: v['--aw-gray-bg'],
      colorError: dark ? '#ff827e' : '#e00000', colorSuccess: dark ? '#49d8a2' : '#009431',
      colorWarning: dark ? '#f5cc58' : '#967d00', colorWarningBg: dark ? '#2c2618' : '#fff9d9', colorWarningBorder: dark ? '#554628' : '#ead58a',
      borderRadius: 6, borderRadiusLG: 8, borderRadiusSM: 4,
      fontSize: f.bodyFont, fontSizeSM: f.tableFont, fontSizeLG: f.pageFont,
      controlHeight: f.controlHeight, controlHeightSM: f.controlHeightSM, controlHeightLG: f.controlHeightLG,
      // antd serializes lineHeightHeadingN as a unitless CSS line-height and multiplies it by the
      // heading font size, so pass the ratio rather than the absolute pixel line height.
      fontSizeHeading1: f.heading1Font, lineHeightHeading1: f.heading1Line / f.heading1Font,
      fontSizeHeading2: f.heading2Font, lineHeightHeading2: f.heading2Line / f.heading2Font,
      fontSizeHeading3: f.heading3Font, lineHeightHeading3: f.heading3Line / f.heading3Font,
      fontSizeHeading4: f.heading4Font, lineHeightHeading4: f.heading4Line / f.heading4Font,
      fontSizeHeading5: f.heading5Font, lineHeightHeading5: f.heading5Line / f.heading5Font,
      fontFamily: FONT_FAMILY,
    },
    components: {
      Input: { colorBgContainer: v['--aw-field'], hoverBg: v['--aw-field'], activeBg: v['--aw-field'] },
      Segmented: { trackBg: v['--aw-gray-bg'], itemSelectedBg: v['--aw-panel'], itemSelectedColor: v['--aw-text'], itemHoverBg: 'transparent', itemHoverColor: v['--aw-text'] },
      Button: { primaryColor: v['--aw-primary-ink'], colorPrimary: v['--aw-primary'], colorPrimaryHover: v['--aw-primary-hover'], colorPrimaryActive: v['--aw-primary-active'], primaryShadow: 'none', dangerShadow: 'none', defaultShadow: 'none', defaultBg: v['--aw-button'], defaultHoverBg: v['--aw-button-hover'], defaultActiveBg: v['--aw-button-active'], defaultColor: v['--aw-text'], defaultHoverColor: v['--aw-accent-text'], defaultActiveColor: v['--aw-primary-active'], defaultBorderColor: v['--aw-border'], defaultHoverBorderColor: v['--aw-primary'], defaultActiveBorderColor: v['--aw-primary-active'] },
      Layout: { headerBg: v['--aw-sidebar'], siderBg: v['--aw-sidebar'], bodyBg: v['--aw-bg'] },
      Table: { headerBg: v['--aw-header-bg'], headerColor: v['--aw-text-2'], rowHoverBg: v['--aw-gray-bg'], cellFontSize: f.tableFont, cellPaddingBlock: 10, cellPaddingInline: 12 },
      Menu: { itemBg: 'transparent', subMenuItemBg: 'transparent', itemSelectedBg: v['--aw-primary-weak'], itemSelectedColor: v['--aw-accent-text'], itemHoverBg: v['--aw-primary-faint'], itemHeight: f.controlHeight, itemBorderRadius: 6, groupTitleFontSize: f.bodyFont, groupTitleColor: v['--aw-accent-text'] },
      Card: { headerFontSize: f.cardFont, headerFontSizeSM: f.tableFont },
      Checkbox: { colorPrimary: v['--aw-primary'], colorPrimaryHover: v['--aw-primary-hover'], colorWhite: v['--aw-primary-ink'] },
      Switch: { colorPrimary: v['--aw-primary'], colorPrimaryHover: v['--aw-primary-hover'], colorTextLightSolid: v['--aw-primary-ink'] },
      Radio: { buttonSolidCheckedBg: v['--aw-primary'], buttonSolidCheckedHoverBg: v['--aw-primary-hover'], buttonSolidCheckedActiveBg: v['--aw-primary-active'], buttonSolidCheckedColor: v['--aw-primary-ink'] },
      Select: { selectorBg: v['--aw-field'], optionSelectedBg: v['--aw-primary-weak'] },
      Tabs: { itemColor: v['--aw-text-2'], itemHoverColor: v['--aw-text'], itemSelectedColor: v['--aw-accent-text'], horizontalItemGutter: 4, horizontalItemPadding: '8px 12px' },
      // 原型 11 模式 B 表单字阶：标签 12/text-2、行距 16（labelFontSize/itemMarginBottom 无 CSS 覆盖路径，走 token）
      Form: { labelFontSize: f.tableFont, labelColor: v['--aw-text-2'], itemMarginBottom: 16 },
      Modal: { boxShadow: v['--aw-shadow-modal'] },
      Tooltip: { fontSize: f.tableFont },
    },
  };
}
