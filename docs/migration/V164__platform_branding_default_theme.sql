-- V164: 平台品牌默认主题收敛为产品默认「默认」(alicloud-blue / #0064C8)
-- 原有的列默认值与种子行写死为橙色，导致全新部署首次打开「平台与主题」选中橙色。
-- 本迁移只处理从未通过界面保存过品牌配置（version = 0）且仍是原始橙色种子的单行，
-- 保留 version 不变以维持「从未保存」信号；gmt_modified 由 ON UPDATE 记录修复时间。
-- 边界：version > 0 的存量部署（含管理员主动选择橙色、只改过平台名或 Logo）一律不覆盖，
-- 这类部署需管理员在页面手动切换。迁移可重复执行：MODIFY COLUMN 为元数据变更，
-- UPDATE 条件精确命中，第二次执行不再修改任何行。
ALTER TABLE platform_branding_config
  MODIFY COLUMN theme_key VARCHAR(64) NOT NULL DEFAULT 'alicloud-blue' COMMENT '主题配色 key';

ALTER TABLE platform_branding_config
  MODIFY COLUMN primary_color VARCHAR(16) NOT NULL DEFAULT '#0064C8' COMMENT '主品牌色';

UPDATE platform_branding_config
SET theme_key = 'alicloud-blue',
    primary_color = '#0064C8'
WHERE id = 1
  AND is_deleted = 0
  AND version = 0
  AND theme_key = 'aliyun-orange'
  AND primary_color = '#f97316';
