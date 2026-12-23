import { useTranslation } from 'react-i18next';
import { PreviewCard } from './PreviewCard';
import { buildChecklistPreview } from './stepPreviewModel';

export interface ChecklistPreviewProps {
  checklistRaw: string;
  gatePolicyRaw?: string | null;
}

export function ChecklistPreview({ checklistRaw, gatePolicyRaw }: ChecklistPreviewProps) {
  const { t } = useTranslation('sdlc');
  const vm = buildChecklistPreview(checklistRaw, gatePolicyRaw);

  if (vm.invalid) {
    return (
      <PreviewCard title={t('fields.checklist')} sum={t('list.unparsableSum')}>
        <pre className="aw-sp-raw">{checklistRaw}</pre>
        <div className="aw-sp-fallback">{t('list.unparsableHint')}</div>
      </PreviewCard>
    );
  }

  return (
    <PreviewCard title={t('fields.checklist')} sum={t('list.checklistCount', { count: vm.count })}>
      {vm.items.map((item, index) => (
        <div className="aw-sp-ck-item" key={`${index}-${item.id}`}>
          <span className="aw-sp-ck-num">{index + 1}</span>
          <div className="aw-sp-ck-body">
            <div className="aw-sp-ck-line">
              <span className="aw-sp-ck-text" title={item.text}>{item.text}</span>
              <span className="aw-sp-ck-id" title={item.id}>{item.id}</span>
            </div>
            {item.allowNotApplicable && (
              <div className="aw-sp-ck-cond">
                <span className="aw-sp-cond-label">{t('stepEditor.checklist.condLabel')}</span>
                <span className="aw-sp-cond" title={item.notApplicableWhen}>{item.notApplicableWhen}</span>
              </div>
            )}
          </div>
        </div>
      ))}
      {vm.legacy && <div className="aw-sp-legacy-hint">{t('list.legacyChecklistHint')}</div>}
      <div className="aw-sp-gate">
        <span>{t('stepEditor.checklist.gateTitle')}</span>
        <span className={vm.gateOn ? 'aw-sp-gate-on' : 'aw-sp-gate-off'}>
          {t(vm.gateOn ? 'list.gateOn' : 'list.gateOff')}
        </span>
      </div>
    </PreviewCard>
  );
}
