import React, { useEffect } from 'react';
import { createRoot } from 'react-dom/client';
import { AutoComplete, Cascader, ConfigProvider, DatePicker, Input, InputNumber, Mentions, Select, TimePicker, TreeSelect } from 'antd';
import { createAppearanceTheme, getAppearanceVariables } from '../src/shared/theme/appearance';
import { getFontScaleVariables } from '../src/shared/theme/fontScale';
import '../src/shared/theme/crystal.css';
import '../src/shared/theme/mobileControls.css';
import '../src/features/chiefOfStaff/chiefOfStaff.css';

if (!import.meta.env.DEV) throw new Error('Input focus fixture is development-only');
const params = new URLSearchParams(location.search);
const layout = params.get('layout') === 'mobile' ? 'mobile' : 'desktop';
const appearance = params.get('appearance') === 'dark' ? 'dark' : 'light';
document.documentElement.dataset.uiLayout = layout;
document.documentElement.dataset.appearance = appearance;
Object.entries({ ...getAppearanceVariables(appearance, '#8145ef'), ...getFontScaleVariables('standard') })
  .forEach(([key, value]) => document.documentElement.style.setProperty(key, value));

type FocusCase = { id: string; owner: string; input?: string; click?: string; kind?: string; status?: 'error' | 'warning'; element: React.ReactNode };
const events: Record<string, unknown> = {};
const changed = (id: string) => (value: unknown) => { events[id] = value; };
const options = ['Alpha', 'Beta'].map(label => ({ value: label, label: <span data-option={label}>{label}</span> }));
const treeOptions = ['Alpha', 'Beta'].map(value => ({ value, title: <span data-option={value}>{value}</span> }));
const cases: FocusCase[] = [
  { id: 'plain', owner: 'input', element: <Input aria-label="Plain input" /> },
  { id: 'prefix', owner: '.ant-input-affix-wrapper', element: <Input prefix="⌕" aria-label="Prefix input" /> },
  { id: 'suffix', owner: '.ant-input-affix-wrapper', element: <Input suffix="units" aria-label="Suffix input" /> },
  { id: 'password', owner: '.ant-input-affix-wrapper', element: <Input.Password aria-label="Password input" /> },
  { id: 'search', owner: '.ant-input-affix-wrapper', element: <Input.Search prefix="⌕" aria-label="Search input" /> },
  { id: 'textarea', owner: 'textarea', element: <Input.TextArea aria-label="Text area" rows={2} /> },
  { id: 'textarea-count', owner: '.ant-input-textarea-affix-wrapper', element: <Input.TextArea showCount aria-label="Counted text area" rows={2} /> },
  { id: 'number', owner: '.ant-input-number', kind: 'number', element: <InputNumber aria-label="Number" onChange={changed('number')} style={{ width: '100%' }} /> },
  { id: 'number-prefix', owner: '.ant-input-number-affix-wrapper', kind: 'number', element: <InputNumber prefix="$" aria-label="Prefixed number" onChange={changed('number-prefix')} style={{ width: '100%' }} /> },
  { id: 'select', owner: '.ant-select-selector', click: '.ant-select-selector', kind: 'select', element: <Select showSearch aria-label="Searchable select" options={options} onChange={changed('select')} /> },
  { id: 'select-multiple', owner: '.ant-select-selector', click: '.ant-select-selector', kind: 'select', element: <Select mode="multiple" aria-label="Multiple select" options={options} onChange={changed('select-multiple')} /> },
  { id: 'tree-select', owner: '.ant-select-selector', click: '.ant-select-selector', kind: 'tree', element: <TreeSelect showSearch aria-label="Tree select" treeData={treeOptions} onChange={changed('tree-select')} /> },
  { id: 'cascader', owner: '.ant-select-selector', click: '.ant-select-selector', kind: 'cascader', element: <Cascader aria-label="Cascader" options={options} onChange={changed('cascader')} /> },
  { id: 'autocomplete', owner: '.ant-select-selector', click: '.ant-select-selector', kind: 'select', element: <AutoComplete aria-label="Autocomplete" options={options} onChange={changed('autocomplete')} /> },
  { id: 'autocomplete-input', owner: 'input', kind: 'select', element: <AutoComplete options={options} onChange={changed('autocomplete-input')}><Input aria-label="Custom autocomplete" /></AutoComplete> },
  { id: 'autocomplete-prefix', owner: '.ant-input-affix-wrapper', kind: 'select', element: <AutoComplete options={options} onChange={changed('autocomplete-prefix')}><Input prefix="⌕" aria-label="Prefixed autocomplete" /></AutoComplete> },
  { id: 'date', owner: '.ant-picker', kind: 'date', element: <DatePicker aria-label="Date" format="YYYY-MM-DD" onChange={changed('date')} /> },
  { id: 'range', owner: '.ant-picker', kind: 'range', element: <DatePicker.RangePicker format="YYYY-MM-DD" onChange={changed('range')} /> },
  { id: 'time', owner: '.ant-picker', kind: 'time', element: <TimePicker aria-label="Time" format="HH:mm" onChange={changed('time')} /> },
  { id: 'mentions', owner: '.ant-mentions', element: <Mentions aria-label="Mentions" options={[{ value: 'Alpha' }, { value: 'Beta' }]} /> },
  { id: 'composer', owner: '.aw-chief-input-shell', kind: 'composer', element: <div className="aw-chief-input-shell"><Input.TextArea variant="borderless" aria-label="Borderless composer" /></div> },
  { id: 'native-input', owner: 'input', kind: 'native', element: <input className="native-control" aria-label="Native input" /> },
  { id: 'native-textarea', owner: 'textarea', kind: 'native', element: <textarea className="native-control" aria-label="Native text area" /> },
  { id: 'error', owner: '.ant-input-affix-wrapper', status: 'error', element: <Input prefix="!" status="error" aria-label="Error input" /> },
  { id: 'warning', owner: '.ant-input-affix-wrapper', status: 'warning', element: <Input prefix="!" status="warning" aria-label="Warning input" /> },
  { id: 'select-error', owner: '.ant-select-selector', click: '.ant-select-selector', kind: 'select', status: 'error', element: <Select showSearch status="error" aria-label="Error select" options={options} onChange={changed('select-error')} /> },
  { id: 'number-warning', owner: '.ant-input-number', kind: 'number', status: 'warning', element: <InputNumber status="warning" aria-label="Warning number" onChange={changed('number-warning')} style={{ width: '100%' }} /> },
  { id: 'disabled', owner: '.ant-input-affix-wrapper', kind: 'disabled', element: <Input prefix="!" disabled value="Disabled value" aria-label="Disabled input" /> },
  { id: 'readonly', owner: '.ant-input-affix-wrapper', kind: 'readonly', element: <Input prefix="!" readOnly value="Read-only value" aria-label="Read-only input" /> },
  { id: 'otp', owner: 'input', input: 'input', kind: 'otp', element: <Input.OTP length={4} aria-label="One-time code" /> },
];
const errors: string[] = [];
window.addEventListener('error', event => errors.push(event.message));
window.addEventListener('unhandledrejection', event => errors.push(String(event.reason)));
Object.assign(window, { __inputFocusFixture: { cases: cases.map(({ element: _, ...meta }) => meta), events, errors, layout, appearance } });

function Fixture() {
  useEffect(() => {
    for (const item of cases) {
      const editor = document.querySelector(`[data-case="${item.id}"]`)?.querySelector<HTMLElement>('input:not([type=hidden]),textarea');
      if (editor) editor.dataset.focusEditor = item.id;
    }
    document.documentElement.dataset.inputFocusReady = 'true';
  }, []);
  return <ConfigProvider theme={createAppearanceTheme(appearance, '#8145ef')} wave={{ disabled: true }}>
    <style>{`body{margin:0;background:var(--aw-bg);color:var(--aw-text);font-family:system-ui}main{max-width:960px;margin:auto;padding:16px}h1{font-size:20px;margin:0 0 16px}.focus-cases{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:16px}.focus-case{min-width:0;padding:12px;border:1px solid var(--aw-border);border-radius:12px;background:var(--aw-panel)}.focus-case h2{font-size:14px;margin:0 0 10px}.focus-case>.ant-select,.focus-case>.ant-picker{width:100%}.native-control{width:100%;min-height:40px;border:1px solid var(--aw-border);border-radius:6px;background:var(--aw-field);color:var(--aw-text);font:inherit;padding:6px}html[data-ui-layout=mobile] .focus-cases{grid-template-columns:1fr}`}</style>
    <main><h1>Isolated input focus acceptance</h1><button data-blur="true">Move focus outside fields</button><div className="focus-cases">{cases.map(item => <section className="focus-case" data-case={item.id} key={item.id}><h2>{item.id}</h2>{item.element}</section>)}</div></main>
  </ConfigProvider>;
}
createRoot(document.getElementById('root')!).render(<Fixture />);
