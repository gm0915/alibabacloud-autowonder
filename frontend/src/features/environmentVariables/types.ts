export type EnvironmentVariableValueType = 'SECRET' | 'PLAIN';

export const PLAIN_VALUE_TYPE: EnvironmentVariableValueType = 'PLAIN';
export const SECRET_VALUE_TYPE: EnvironmentVariableValueType = 'SECRET';

export interface EnvironmentVariable {
  id: number;
  name: string;
  /** SECRET 为服务端固定脱敏占位符，PLAIN 为实际明文值。 */
  value: string;
  /** 旧接口响应不带类型，按 SECRET 处理。 */
  valueType?: EnvironmentVariableValueType;
  description: string | null;
  /** 预置说明展示键；用户编辑说明或改名后为 null。 */
  descriptionLabelKey?: string | null;
  gmtCreate: string;
  gmtModified: string;
  version: number;
  onlineMountCount?: number;
  draftMountCount?: number;
}

export interface CreateEnvironmentVariableInput {
  name: string;
  value: string;
  description?: string;
  /** 不传时服务端按 SECRET 处理。 */
  valueType?: EnvironmentVariableValueType;
  /** 选中的预置键；服务端有限注册表校验后才记录说明来源。 */
  presetKey?: 'qoder' | 'qodercn';
}

export interface UpdateEnvironmentVariableInput {
  name: string;
  description?: string;
  updateValue: boolean;
  value?: string;
  /** 不传时服务端保持变量已有类型。 */
  valueType?: EnvironmentVariableValueType;
}
