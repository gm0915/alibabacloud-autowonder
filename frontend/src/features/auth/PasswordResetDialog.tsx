import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useQuery } from '@tanstack/react-query';
import { Button, Input, Modal } from 'antd';
import type { InputRef } from 'antd';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { AdministratorContactList } from '@/shared/ui/AdministratorContactList';
import { ApiError, ErrorCodes } from '@/shared/types/common';
import {
  PASSWORD_RESET_CONTACTS_QUERY_KEY,
  confirmPasswordReset,
  fetchPasswordResetAdministratorContacts,
  lookupPasswordResetAccount,
  sendPasswordResetCode,
  verifyPasswordResetCode,
} from './passwordResetApi';
import type { SendCodeResult } from './emailVerificationApi';

interface Props {
  open: boolean;
  verificationEnabled: boolean;
  resendIntervalSeconds: number;
  onClose: () => void;
  onPolicyDisabled: () => void;
  onPasswordReset: () => void;
}

type Busy = 'lookup' | 'send' | 'verify' | 'confirm' | null;

export function PasswordResetDialog({
  open,
  verificationEnabled,
  resendIntervalSeconds,
  onClose,
  onPolicyDisabled,
  onPasswordReset,
}: Props) {
  const { t } = useTranslation('auth');
  const [email, setEmail] = useState('');
  const [username, setUsername] = useState<string | null>(null);
  const [lookedUp, setLookedUp] = useState(false);
  const [canReset, setCanReset] = useState(false);
  const [code, setCode] = useState('');
  const [challenge, setChallenge] = useState<SendCodeResult | null>(null);
  const [sentTo, setSentTo] = useState('');
  const [secondsLeft, setSecondsLeft] = useState(0);
  const [codeSent, setCodeSent] = useState(false);
  const [resetProof, setResetProof] = useState<string | null>(null);
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<Busy>(null);
  const [successUsername, setSuccessUsername] = useState<string | null>(null);
  const [copyMessage, setCopyMessage] = useState<string | null>(null);
  const lookupSeq = useRef(0);
  const successInputRef = useRef<InputRef>(null);

  const contactsQuery = useQuery({
    queryKey: PASSWORD_RESET_CONTACTS_QUERY_KEY,
    queryFn: fetchPasswordResetAdministratorContacts,
    enabled: open && !verificationEnabled,
    retry: false,
  });

  useEffect(() => {
    if (!open) return;
    lookupSeq.current += 1;
    setEmail('');
    setUsername(null);
    setLookedUp(false);
    setCanReset(false);
    setCode('');
    setChallenge(null);
    setSentTo('');
    setSecondsLeft(0);
    setCodeSent(false);
    setResetProof(null);
    setNewPassword('');
    setConfirmPassword('');
    setError(null);
    setBusy(null);
    setSuccessUsername(null);
    setCopyMessage(null);
  }, [open]);

  useEffect(() => {
    if (secondsLeft <= 0) return undefined;
    const timer = window.setTimeout(() => setSecondsLeft((value) => value - 1), 1000);
    return () => window.clearTimeout(timer);
  }, [secondsLeft]);

  if (!verificationEnabled) {
    const contacts = contactsQuery.data ?? [];
    return (
      <Modal
        open={open}
        title={t('passwordReset.contactTitle')}
        width={520}
        closable={false}
        maskClosable={false}
        destroyOnHidden
        onOk={onClose}
        okText={t('passwordReset.ok')}
        cancelButtonProps={{ style: { display: 'none' } }}
      >
        <p>{t('passwordReset.contactHint')}</p>
        {contacts.length > 0 && (
          <AdministratorContactList
            contacts={contacts}
            title={t('contacts.title')}
            emptyText={t('contacts.empty')}
          />
        )}
      </Modal>
    );
  }

  const handleError = (e: unknown, fallback: string) => {
    if (e instanceof ApiError) {
      if (e.code === ErrorCodes.PASSWORD_RESET_DISABLED) {
        onPolicyDisabled();
        return;
      }
      // 普通密码登录关闭时找回流程整体失效：关闭弹窗并让登录页刷新策略。
      if (e.code === ErrorCodes.PASSWORD_LOGIN_DISABLED) {
        onPolicyDisabled();
        onClose();
        return;
      }
      setError(e.message || fallback);
      return;
    }
    setError(fallback);
  };

  const clearMatchState = () => {
    setUsername(null);
    setLookedUp(false);
    setCanReset(false);
    setChallenge(null);
    setSentTo('');
    setSecondsLeft(0);
    setCodeSent(false);
    setCode('');
    setResetProof(null);
    setNewPassword('');
    setConfirmPassword('');
  };

  const onEmailChange = (value: string) => {
    // 迟到的查询响应属于旧邮箱，必须丢弃。
    lookupSeq.current += 1;
    setEmail(value);
    clearMatchState();
    setError(null);
  };

  const lookup = async () => {
    const target = email.trim();
    if (!target || !target.includes('@')) {
      setError(t('passwordReset.emailInvalid'));
      return;
    }
    const seq = ++lookupSeq.current;
    clearMatchState();
    setError(null);
    setBusy('lookup');
    try {
      const result = await lookupPasswordResetAccount(target);
      if (seq !== lookupSeq.current) return;
      setLookedUp(true);
      if (!result.found) {
        setError(t('passwordReset.notFound'));
        return;
      }
      setUsername(result.username ?? '');
      setCanReset(result.canReset);
      if (!result.canReset) {
        setError(t('passwordReset.notAllowed'));
      }
    } catch (e) {
      if (seq !== lookupSeq.current) return;
      handleError(e, t('passwordReset.requestFailed'));
    } finally {
      setBusy(null);
    }
  };

  const sendCode = async () => {
    const target = email.trim();
    if (!canReset || !target) return;
    const seq = lookupSeq.current;
    setBusy('send');
    setError(null);
    try {
      const result = await sendPasswordResetCode(target);
      if (seq !== lookupSeq.current) return;
      setChallenge(result);
      setSentTo(target);
      setSecondsLeft(resendIntervalSeconds);
      setCodeSent(true);
      setCode('');
    } catch (e) {
      if (seq !== lookupSeq.current) return;
      handleError(e, t('passwordReset.sendFailed'));
    } finally {
      setBusy(null);
    }
  };

  const verify = async () => {
    const target = email.trim();
    if (!challenge || sentTo !== target || !code.trim()) {
      setError(t('passwordReset.codeRequired'));
      return;
    }
    const seq = lookupSeq.current;
    setBusy('verify');
    setError(null);
    try {
      const result = await verifyPasswordResetCode({
        email: target,
        challengeId: challenge.challengeId,
        code: code.trim(),
      });
      // 迟到的验码响应属于旧邮箱与旧挑战，不能带入新邮箱的密码步骤。
      if (seq !== lookupSeq.current) return;
      setResetProof(result.resetProof);
    } catch (e) {
      if (seq !== lookupSeq.current) return;
      handleError(e, t('passwordReset.codeInvalid'));
    } finally {
      setBusy(null);
    }
  };

  const submit = async () => {
    if (newPassword.trim().length < 6) {
      setError(t('passwordReset.passwordTooShort'));
      return;
    }
    if (newPassword !== confirmPassword) {
      setError(t('passwordReset.passwordMismatch'));
      return;
    }
    if (!resetProof) return;
    setBusy('confirm');
    setError(null);
    try {
      const result = await confirmPasswordReset({
        email: email.trim(),
        resetProof,
        newPassword,
      });
      setSuccessUsername(result.username || username || '');
      onPasswordReset();
    } catch (e) {
      handleError(e, t('passwordReset.requestFailed'));
    } finally {
      setBusy(null);
    }
  };

  const cancel = () => {
    clearMatchState();
    setError(null);
    onClose();
  };

  const copyUsername = async () => {
    const value = successUsername ?? '';
    try {
      if (!(await copyTextToClipboard(value, 'manual'))) throw new Error('clipboard-unavailable');
      if (successUsername === null) return;
      setCopyMessage(t('passwordReset.copied'));
    } catch {
      if (successUsername === null) return;
      successInputRef.current?.focus();
      successInputRef.current?.select();
      setCopyMessage(t('passwordReset.copyFailed'));
    }
  };

  const closeSuccess = () => {
    setSuccessUsername(null);
    setCopyMessage(null);
    onClose();
  };

  const verified = resetProof !== null;
  const footer = (
    <>
      <Button onClick={cancel} disabled={busy === 'confirm'}>{t('passwordReset.cancel')}</Button>
      {verified ? (
        <Button type="primary" loading={busy === 'confirm'} disabled={busy !== null && busy !== 'confirm'} onClick={submit}>
          {t('passwordReset.submit')}
        </Button>
      ) : canReset ? (
        <Button type="primary" loading={busy === 'verify'} disabled={busy !== null && busy !== 'verify'} onClick={verify}>
          {t('passwordReset.verify')}
        </Button>
      ) : null}
    </>
  );

  return (
    <>
      <Modal
        open={open && successUsername === null}
        title={t('passwordReset.resetTitle')}
        width={520}
        closable={false}
        maskClosable={false}
        destroyOnHidden
        onCancel={cancel}
        footer={footer}
      >
        <p>{t('passwordReset.resetHint')}</p>
        {!verified && (
          <div className="password-reset-field">
            <label htmlFor="password-reset-email">{t('passwordReset.email')}</label>
            <div className="password-reset-inline">
              <Input
                id="password-reset-email"
                value={email}
                autoComplete="off"
                onChange={(event) => onEmailChange(event.target.value)}
                onPressEnter={lookup}
              />
              <Button
                onClick={lookup}
                loading={busy === 'lookup'}
                disabled={busy !== null && busy !== 'lookup'}
              >
                {t('passwordReset.lookup')}
              </Button>
            </div>
          </div>
        )}
        {lookedUp && username !== null && (
          <div className="password-reset-field">
            <label htmlFor="password-reset-username">{t('passwordReset.matchedUsername')}</label>
            <Input id="password-reset-username" value={username} readOnly />
          </div>
        )}
        {!verified && canReset && (
          <div className="password-reset-field">
            <label htmlFor="password-reset-code">{t('passwordReset.code')}</label>
            <div className="password-reset-inline">
              <Input
                id="password-reset-code"
                value={code}
                inputMode="numeric"
                autoComplete="one-time-code"
                maxLength={6}
                onChange={(event) => setCode(event.target.value)}
              />
              <Button
                onClick={sendCode}
                loading={busy === 'send'}
                disabled={secondsLeft > 0 || (busy !== null && busy !== 'send')}
              >
                {secondsLeft > 0
                  ? t('passwordReset.resendIn', { seconds: secondsLeft })
                  : challenge ? t('passwordReset.resend') : t('passwordReset.sendCode')}
              </Button>
            </div>
            {codeSent && <div className="password-reset-hint" role="status">{t('passwordReset.codeSent')}</div>}
          </div>
        )}
        {verified && (
          <>
            <div className="password-reset-field">
              <label htmlFor="password-reset-new-password">{t('passwordReset.newPassword')}</label>
              <Input.Password
                id="password-reset-new-password"
                value={newPassword}
                autoComplete="new-password"
                onChange={(event) => setNewPassword(event.target.value)}
              />
            </div>
            <div className="password-reset-field">
              <label htmlFor="password-reset-confirm-password">{t('passwordReset.confirmPassword')}</label>
              <Input.Password
                id="password-reset-confirm-password"
                value={confirmPassword}
                autoComplete="new-password"
                onChange={(event) => setConfirmPassword(event.target.value)}
              />
            </div>
          </>
        )}
        {error && <p className="password-reset-error" role="alert">{error}</p>}
      </Modal>
      <Modal
        open={successUsername !== null}
        title={t('passwordReset.successTitle')}
        width={520}
        closable={false}
        maskClosable={false}
        destroyOnHidden
        onOk={closeSuccess}
        okText={t('passwordReset.ok')}
        cancelButtonProps={{ style: { display: 'none' } }}
      >
        <p>{t('passwordReset.successHint')}</p>
        <div className="password-reset-field">
          <label htmlFor="password-reset-success-username">{t('passwordReset.matchedUsername')}</label>
          <Input
            id="password-reset-success-username"
            ref={successInputRef}
            value={successUsername ?? ''}
            readOnly
            suffix={(
              <Button
                type="text"
                size="small"
                aria-label={t('passwordReset.copyUsername')}
                title={t('passwordReset.copyUsername')}
                onClick={copyUsername}
                icon={<AwStrokeIcon name="copy" />}
              />
            )}
          />
          {copyMessage && <div className="password-reset-hint" role="status">{copyMessage}</div>}
        </div>
      </Modal>
    </>
  );
}
