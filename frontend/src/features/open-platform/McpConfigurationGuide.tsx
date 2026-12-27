import { useId, useState } from 'react';
import { Button, message, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatNumber } from '@/shared/i18n/format';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { NoticeTip } from '@/shared/ui/NoticeTip';
import './McpConfigurationGuide.css';

const ARCHIVE_NAME = 'autowonder-configuration-guide.zip';
const ARCHIVE_BYTES = 67425;
const TOPICS = ['concepts', 'squad', 'roles', 'contracts', 'development', 'preflight', 'examples'] as const;
const SCENARIOS = ['review', 'create'] as const;
const STEPS = ['download', 'install', 'connect'] as const;
const CONNECT_STEP = 'connect';
type Scenario = typeof SCENARIOS[number];

export function McpConfigurationGuide({ onOpenInstall }: { onOpenInstall: () => void }) {
  const { t } = useTranslation('mcp');
  const [scenario, setScenario] = useState<Scenario>('create');
  const [expanded, setExpanded] = useState(false);
  const promptId = useId();
  const prompt = t(`guide.prompts.${scenario}`);
  const isCreateScenario = scenario === 'create';
  const copyPrompt = async () => {
    const copied = await copyTextToClipboard(prompt);
    if (copied) {
      message.success(t('guide.copied'));
    } else {
      setExpanded(true);
      message.warning(t('copyFailed'));
    }
  };

  return (
    <div className="mcp-guide">
      <NoticeTip kind="info" title={t('guide.notice')} />
      <div className="mcp-guide-download">
        <div className="mcp-guide-download-main">
          <span className="mcp-guide-file-icon" aria-hidden="true"><AwStrokeIcon name="book" size={27} /></span>
          <div className="mcp-guide-file-info">
            <h3>{t('guide.packageTitle')}</h3>
            <div className="mcp-guide-filename">{ARCHIVE_NAME}</div>
            <div className="mcp-guide-meta">
              <Tag>{t('guide.archiveType')}</Tag>
              <span>{t('guide.archiveMeta', { size: formatNumber(ARCHIVE_BYTES / 1024, { maximumFractionDigits: 1 }) })}</span>
            </div>
          </div>
          <div className="mcp-guide-download-action">
            <Button type="primary" icon={<AwStrokeIcon name="dl" />} href={`${import.meta.env.BASE_URL}downloads/${ARCHIVE_NAME}`} download={ARCHIVE_NAME}>
              {t('guide.download')}
            </Button>
            <div className="mcp-guide-hint">{t('guide.downloadHint')}</div>
          </div>
        </div>
        <details className="mcp-guide-contents">
          <summary>{t('guide.contentsSummary')}<AwStrokeIcon name="chev-d" size={14} /></summary>
          <ul>{TOPICS.map(topic => <li key={topic}><AwStrokeIcon name="check" size={13} />{t(`guide.topics.${topic}`)}</li>)}</ul>
        </details>
      </div>

      <div className="mcp-guide-section-head"><h3>{t('guide.getStarted')}</h3><span>{t('guide.stepsSummary')}</span></div>
      <ol className="mcp-guide-steps">
        {STEPS.map((step, index) => (
          <li key={step}>
            <div className="mcp-guide-step-head"><span aria-hidden="true">{formatNumber(index + 1)}</span><h3>{t(`guide.steps.${step}.title`)}</h3></div>
            <p>{t(`guide.steps.${step}.body`)}</p>
            {step === CONNECT_STEP
              ? <Button type="link" className="mcp-guide-text-button" onClick={onOpenInstall}>{t('guide.openInstall')}<AwStrokeIcon name="chev-r" size={13} /></Button>
              : <p>{t(`guide.steps.${step}.hint`)}</p>}
          </li>
        ))}
      </ol>

      <div className="mcp-guide-example">
        <div className="mcp-guide-example-head">
          <h3>{t('guide.tryPrompt')}</h3>
          <Button type="link" className="mcp-guide-text-button" icon={<AwStrokeIcon name="copy" />} onClick={copyPrompt}>{t('guide.copyPrompt')}</Button>
        </div>
        <div className="mcp-guide-scenarios" role="group" aria-label={t('guide.chooseScenario')}>
          {SCENARIOS.map(key => <Button key={key} aria-pressed={scenario === key} aria-controls={promptId} onClick={() => { setScenario(key); setExpanded(false); }}>{t(`guide.scenarios.${key}`)}</Button>)}
        </div>
        <div className="mcp-guide-prompt-box">
          <div id={promptId} className={isCreateScenario && !expanded ? 'mcp-guide-prompt mcp-guide-prompt-collapsed' : 'mcp-guide-prompt'}>{prompt}</div>
          {isCreateScenario ? <Button type="link" className="mcp-guide-text-button mcp-guide-expand" aria-expanded={expanded} aria-controls={promptId} onClick={() => setExpanded(value => !value)}>
            {expanded ? t('guide.collapsePrompt') : t('guide.expandPrompt')}<AwStrokeIcon name="chev-d" size={13} />
          </Button> : null}
        </div>
      </div>
      <div className="mcp-guide-footnote">{t('guide.footnote')}</div>
    </div>
  );
}
