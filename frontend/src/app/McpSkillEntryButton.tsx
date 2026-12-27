import { useEffect, useState } from 'react';
import { Button, Popover, Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import './mcpSkillEntry.css';

export const MCP_SKILL_HINT_KEY = 'autowonder.mcpSkillEntry.hintSeen';
export const MCP_SKILL_SETTINGS_PATH = '/profile/settings?tab=mcp&view=guide';

export function readMcpSkillHintSeen(): boolean {
  try {
    return localStorage.getItem(MCP_SKILL_HINT_KEY) === '1';
  } catch {
    return false;
  }
}

export function markMcpSkillHintSeen() {
  try {
    localStorage.setItem(MCP_SKILL_HINT_KEY, '1');
  } catch {
    /* ignore */
  }
}

export function McpSkillEntryButton() {
  const { t } = useTranslation('mcpEntry');
  const { isMobile } = useDisplayMode();
  const navigate = useNavigate();
  const location = useLocation();
  const [hintOpen, setHintOpen] = useState(() => !readMcpSkillHintSeen());

  const closeHint = () => {
    setHintOpen(false);
    markMcpSkillHintSeen();
  };

  useEffect(() => {
    if (!hintOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') closeHint();
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [hintOpen]);

  const handleClick = () => {
    closeHint();
    if (location.pathname === '/profile/settings') {
      navigate(MCP_SKILL_SETTINGS_PATH, { replace: true });
    } else {
      navigate(MCP_SKILL_SETTINGS_PATH);
    }
  };

  const button = (
    <Button
      type="text"
      className={`aw-mcp-entry${isMobile ? ' aw-mcp-entry-compact' : ''}`}
      aria-label={t('ariaLabel')}
      icon={<AwStrokeIcon name="api" size={isMobile ? 15 : 16} />}
      onClick={handleClick}
    >
      <span className="aw-mcp-entry-label">{t('label')}</span>
    </Button>
  );

  return (
    <Popover
      open={hintOpen}
      placement="bottomRight"
      trigger={[]}
      overlayClassName="aw-mcp-entry-popover"
      content={(
        <div className="aw-mcp-entry-hint" role="status">
          <span className="aw-mcp-entry-hint-text">{t('tooltip')}</span>
          <Button
            type="text"
            size="small"
            className="aw-mcp-entry-hint-close"
            aria-label={t('closeHint')}
            icon={<AwStrokeIcon name="x" size={12} />}
            onClick={closeHint}
          />
        </div>
      )}
    >
      <span className="aw-mcp-entry-wrap">
        <Tooltip title={t('tooltip')} placement="bottom" trigger={['hover', 'focus']} open={hintOpen ? false : undefined}>
          {button}
        </Tooltip>
      </span>
    </Popover>
  );
}
